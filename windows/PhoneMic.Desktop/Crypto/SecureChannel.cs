using System.Buffers.Binary;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using PhoneMic.Desktop.Protocol;

namespace PhoneMic.Desktop.Crypto;

public interface ICryptoProvider
{
    string AlgorithmName { get; }
    byte[] Encrypt(byte[] plaintext);
    byte[] Decrypt(byte[] ciphertext);
}

public sealed class XChaCha20Provider : ICryptoProvider
{
    private readonly byte[] _sessionKey;
    private ulong _txSeq;
    private ulong _rxSeq;

    public XChaCha20Provider(byte[] sessionKey)
    {
        if (sessionKey.Length != NaClPrimitives.KeyBytes)
            throw new ArgumentException("Session key must be 32 bytes");
        _sessionKey = (byte[])sessionKey.Clone();
    }

    public string AlgorithmName => "xchacha20";

    public byte[] Encrypt(byte[] plaintext)
    {
        Span<byte> aad = stackalloc byte[8];
        BinaryPrimitives.WriteUInt64BigEndian(aad, _txSeq);
        var nonce = NaClPrimitives.RandomBytes(NaClPrimitives.NonceBytes);
        var ct = NaClPrimitives.XChaCha20Poly1305Encrypt(plaintext, aad, nonce, _sessionKey);
        _txSeq++;
        return ct;
    }

    public byte[] Decrypt(byte[] ciphertext)
    {
        Span<byte> aad = stackalloc byte[8];
        BinaryPrimitives.WriteUInt64BigEndian(aad, _rxSeq);
        var pt = NaClPrimitives.XChaCha20Poly1305Decrypt(ciphertext, aad, _sessionKey);
        _rxSeq++;
        return pt;
    }
}

public sealed class NaClBoxProvider : ICryptoProvider
{
    private readonly byte[] _sessionKey;
    private ulong _txSeq;
    private ulong _rxSeq;

    public NaClBoxProvider(byte[] sessionKey)
    {
        if (sessionKey.Length != NaClPrimitives.KeyBytes)
            throw new ArgumentException("Session key must be 32 bytes");
        _sessionKey = (byte[])sessionKey.Clone();
    }

    public string AlgorithmName => "xsalsa20";

    public byte[] Encrypt(byte[] plaintext)
    {
        var body = new byte[8 + plaintext.Length];
        BinaryPrimitives.WriteUInt64BigEndian(body.AsSpan(0, 8), _txSeq);
        Buffer.BlockCopy(plaintext, 0, body, 8, plaintext.Length);

        var nonce = NaClPrimitives.RandomBytes(NaClPrimitives.NonceBytes);
        var tagAndCt = NaClPrimitives.SecretBoxDetachedEncrypt(body, nonce, _sessionKey);

        var outBuf = new byte[NaClPrimitives.NonceBytes + tagAndCt.Length];
        Buffer.BlockCopy(nonce, 0, outBuf, 0, NaClPrimitives.NonceBytes);
        Buffer.BlockCopy(tagAndCt, 0, outBuf, NaClPrimitives.NonceBytes, tagAndCt.Length);
        _txSeq++;
        return outBuf;
    }

    public byte[] Decrypt(byte[] ciphertext)
    {
        if (ciphertext.Length < NaClPrimitives.NonceBytes + NaClPrimitives.MacBytes + 8)
            throw new CryptographicException("XSalsa20 ciphertext too short");

        var nonce = ciphertext.AsSpan(0, NaClPrimitives.NonceBytes);
        var tagAndCt = ciphertext.AsSpan(NaClPrimitives.NonceBytes);
        var body = NaClPrimitives.SecretBoxDetachedDecrypt(tagAndCt, nonce, _sessionKey);
        var seq = BinaryPrimitives.ReadUInt64BigEndian(body.AsSpan(0, 8));
        if (seq != _rxSeq)
            throw new CryptographicException($"Replay sequence mismatch: got {seq}, expected {_rxSeq}");

        _rxSeq++;
        var pt = new byte[body.Length - 8];
        Buffer.BlockCopy(body, 8, pt, 0, pt.Length);
        return pt;
    }
}

/// <summary>
/// 跨连接共享的 PC 端长期 E2EE 身份配置，与 Python 版 identity.json 完全兼容。
/// </summary>
public sealed class SecureChannel
{
    public static readonly string[] OfferedAlgorithms = ["xchacha20", "xsalsa20"];

    private readonly byte[] _privateKey;
    private readonly byte[] _publicKey;
    public string AuthMethod { get; }
    public string Mode { get; }
    public string SecretPath { get; }
    public bool AutoApprove => AuthMethod == "auto";
    public byte[] PublicKeyBytes => (byte[])_publicKey.Clone();
    public string PublicKeyB64 => NaClPrimitives.ToBase64Url(_publicKey);
    public string PublicKeyFingerprint => PublicKeyB64.Length >= 8 ? PublicKeyB64[..8] : PublicKeyB64;

    public SecureChannel(string authMethod, string mode, bool persistIdentity, bool rotateIdentity = false, string? configDir = null)
    {
        AuthMethod = authMethod;
        Mode = mode;

        if (persistIdentity && !string.IsNullOrEmpty(configDir))
        {
            (_privateKey, var persistedSecret) = LoadOrCreateIdentity(configDir, rotateIdentity);
            _publicKey = NaClPrimitives.X25519Base(_privateKey);
            SecretPath = authMethod == "url_fragment" ? persistedSecret : "";
        }
        else
        {
            (_publicKey, _privateKey) = NaClPrimitives.GenerateKeyPair();
            SecretPath = authMethod == "url_fragment" ? GenerateSecretPath() : "";
        }
    }

    public string AppendToUrl(string baseUrl)
    {
        if (AuthMethod is "tofu" or "auto")
            return baseUrl;
        var url = baseUrl.EndsWith('/') ? baseUrl : baseUrl + "/";
        if (!string.IsNullOrEmpty(SecretPath))
            url += SecretPath + "/";
        return $"{url}#k={PublicKeyB64}&a={string.Join(",", OfferedAlgorithms)}";
    }

    public SecureSession NewSession() => new(this);

    internal (string Algo, byte[] SessionKey) HandleSealedAuth(byte[] sealedData)
    {
        var inner = NaClPrimitives.BoxSealOpen(sealedData, _publicKey, _privateKey);
        using var doc = JsonDocument.Parse(inner);
        var root = doc.RootElement;
        var algo = root.GetProperty("algo").GetString() ?? throw new CryptographicException("Missing algo");
        var pkB64 = root.GetProperty("pk").GetString() ?? throw new CryptographicException("Missing pk");
        if (!OfferedAlgorithms.Contains(algo))
            throw new CryptographicException($"Algorithm '{algo}' not allowed");

        var phonePk = NaClPrimitives.FromBase64Url(pkB64);
        var shared = NaClPrimitives.X25519(_privateKey, phonePk);
        var sessionKey = NaClPrimitives.Blake2b(shared, 32);
        return (algo, sessionKey);
    }

    internal (string Algo, byte[] SessionKey) HandleTofuAuth(string algo, byte[] phonePk)
    {
        if (!OfferedAlgorithms.Contains(algo))
            throw new CryptographicException($"Algorithm '{algo}' not allowed");
        var shared = NaClPrimitives.X25519(_privateKey, phonePk);
        var sessionKey = NaClPrimitives.Blake2b(shared, 32);
        return (algo, sessionKey);
    }

    private static string GenerateSecretPath() => NaClPrimitives.ToBase64Url(NaClPrimitives.RandomBytes(24));

    private static (byte[] PrivateKey, string SecretPath) LoadOrCreateIdentity(string configDir, bool rotate)
    {
        var path = Path.Combine(configDir, "identity.json");
        if (!rotate && File.Exists(path))
        {
            try
            {
                using var doc = JsonDocument.Parse(File.ReadAllText(path, Encoding.UTF8));
                var skB64 = doc.RootElement.GetProperty("private_key").GetString();
                var sp = doc.RootElement.GetProperty("secret_path").GetString();
                if (!string.IsNullOrEmpty(skB64) && !string.IsNullOrEmpty(sp))
                {
                    var sk = NaClPrimitives.FromBase64Url(skB64);
                    if (sk.Length == 32)
                        return (sk, sp);
                }
            }
            catch
            {
                // 损坏时重新生成
            }
        }

        var (_, priv) = NaClPrimitives.GenerateKeyPair();
        var secretPath = GenerateSecretPath();
        try
        {
            Directory.CreateDirectory(configDir);
            var json = JsonSerializer.Serialize(new
            {
                private_key = NaClPrimitives.ToBase64Url(priv),
                secret_path = secretPath
            }, new JsonSerializerOptions { WriteIndented = true });
            File.WriteAllText(path, json, Encoding.UTF8);
        }
        catch
        {
            // 写盘失败不影响本次会话运行
        }
        return (priv, secretPath);
    }
}

public sealed class SecureSession
{
    private readonly SecureChannel _channel;
    private ICryptoProvider? _provider;
    private byte[]? _phonePublic;
    private byte[]? _challengeNonce;
    private readonly object _txLock = new();
    private readonly object _rxLock = new();

    public bool IsAuthenticated { get; private set; }
    public bool IsTofuFirst { get; private set; }
    public bool AutoApprove => _channel.AutoApprove;
    public string? Pin { get; private set; }
    public byte[]? PhonePublic => _phonePublic;
    public string NegotiatedAlgorithm => _provider?.AlgorithmName ?? "none";

    public SecureSession(SecureChannel channel)
    {
        _channel = channel;
    }

    public (string Algo, byte[]? SessionKey, string? Pin, byte[]? PhonePk) ReceiveAuth(Dictionary<string, object?> authMsg)
    {
        if (authMsg.TryGetValue("data", out var dataObj) && dataObj != null)
        {
            if (dataObj is not byte[] sealedBytes)
                throw new CryptographicException("Invalid auth data encoding");
            var (algo, key) = _channel.HandleSealedAuth(sealedBytes);
            return (algo, key, null, null);
        }

        var algoStr = authMsg.TryGetValue("algo", out var a) ? a as string : null;
        var pkBytes = authMsg.TryGetValue("pk", out var p) ? p as byte[] : null;
        if (string.IsNullOrEmpty(algoStr) || pkBytes == null || pkBytes.Length != 32)
            throw new CryptographicException("Missing or invalid algo/pk in TOFU auth");

        IsTofuFirst = true;
        _phonePublic = pkBytes;
        Pin = RandomNumberGenerator.GetInt32(0, 10000).ToString("D4");
        _challengeNonce = NaClPrimitives.RandomBytes(16);
        return (algoStr, null, Pin, _phonePublic);
    }

    public void CreateProvider(string algo, byte[] sessionKey)
    {
        _provider = algo switch
        {
            "xchacha20" => new XChaCha20Provider(sessionKey),
            "xsalsa20" => new NaClBoxProvider(sessionKey),
            _ => throw new CryptographicException($"Unknown algorithm: {algo}")
        };
    }

    public void CompleteTofuAuth(string algo, byte[] phonePk)
    {
        var (a, key) = _channel.HandleTofuAuth(algo, phonePk);
        CreateProvider(a, key);
    }

    public byte[] MakeSealedPin()
    {
        if (!IsTofuFirst || _phonePublic == null || Pin == null || _challengeNonce == null)
            throw new CryptographicException("Sealed pin only valid for TOFU first handshake");

        var innerJson = JsonSerializer.SerializeToUtf8Bytes(new
        {
            pin = Pin,
            nonce = NaClPrimitives.ToBase64Url(_challengeNonce)
        });
        var sealedBox = NaClPrimitives.BoxSeal(innerJson, _phonePublic);
        return MsgPack.Encode(new Dictionary<string, object?>
        {
            ["type"] = "sealed",
            ["data"] = sealedBox
        });
    }

    public byte[] MakeAuthChallenge()
    {
        if (IsTofuFirst)
        {
            if (_phonePublic == null || _challengeNonce == null)
                throw new CryptographicException("Invalid TOFU state");
            var innerJson = JsonSerializer.SerializeToUtf8Bytes(new
            {
                pk = _channel.PublicKeyB64,
                nonce = NaClPrimitives.ToBase64Url(_challengeNonce)
            });
            var sealedBox = NaClPrimitives.BoxSeal(innerJson, _phonePublic);
            return MsgPack.Encode(new Dictionary<string, object?>
            {
                ["type"] = "auth_challenge",
                ["data"] = sealedBox
            });
        }

        _challengeNonce = NaClPrimitives.RandomBytes(16);
        return Wrap(new Dictionary<string, object?>
        {
            ["type"] = "auth_challenge",
            ["nonce"] = _challengeNonce
        });
    }

    public bool VerifyAuthProof(Dictionary<string, object?>? proofMsg)
    {
        if (proofMsg == null || _challengeNonce == null) return false;
        if (!proofMsg.TryGetValue("type", out var t) || t as string != "auth_proof") return false;
        if (!proofMsg.TryGetValue("nonce", out var n) || n is not byte[] got) return false;
        if (!NaClPrimitives.ConstantTimeEquals(got, _challengeNonce)) return false;
        IsAuthenticated = true;
        return true;
    }

    public byte[] Wrap(Dictionary<string, object?> message)
    {
        var plaintext = MsgPack.Encode(message);
        if (_provider == null) return plaintext;
        lock (_txLock)
        {
            return _provider.Encrypt(plaintext);
        }
    }

    public Dictionary<string, object?>? Unwrap(byte[] raw)
    {
        try
        {
            byte[] plaintext;
            if (_provider == null)
            {
                plaintext = raw;
            }
            else
            {
                lock (_rxLock)
                {
                    plaintext = _provider.Decrypt(raw);
                }
            }
            return MsgPack.DecodeMap(plaintext);
        }
        catch
        {
            return null;
        }
    }
}
