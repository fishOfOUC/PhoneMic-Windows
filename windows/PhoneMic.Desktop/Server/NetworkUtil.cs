using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace PhoneMic.Desktop.Server;

public sealed record NetworkCandidate(string Name, string Ip, string Mac, int Score)
{
    public string DisplayLabel => $"{Ip}  ({Name})";
    public override string ToString() => DisplayLabel;
}

public static class NetworkUtil
{
    private static readonly string[] VirtualKeywords =
    [
        "virtual", "vmware", "virtualbox", "vbox", "hyper-v", "vethernet",
        "wsl", "docker", "tailscale", "zerotier", "wireguard", "tap", "tun",
        "bluetooth", "loopback", "clash", "mihomo", "sing-box", "meta"
    ];

    public static List<NetworkCandidate> GetLanCandidates()
    {
        var list = new List<NetworkCandidate>();
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up) continue;
            if (ni.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;

            var nameLower = (ni.Name + " " + ni.Description).ToLowerInvariant();
            bool isVirtual = VirtualKeywords.Any(k => nameLower.Contains(k));
            var mac = string.Join(":", ni.GetPhysicalAddress().GetAddressBytes().Select(b => b.ToString("X2")));

            var props = ni.GetIPProperties();
            bool hasGateway = props.GatewayAddresses.Any(g => g.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.Any.Equals(g.Address));

            foreach (var ua in props.UnicastAddresses)
            {
                if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                var ip = ua.Address.ToString();
                if (ip.StartsWith("127.") || ip.StartsWith("169.254.")) continue;
                // 可绑定性由 CanBind 实际试绑校验（换网后旧 DHCP 租约可能残留在网卡上）

                int score = 0;
                if (hasGateway) score += 50;
                if (!isVirtual) score += 40;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Wireless80211) score += 20;
                else if (ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet) score += 15;
                if (ip.StartsWith("192.168.") || ip.StartsWith("10.") || ip.StartsWith("172.")) score += 10;

                // 虚拟网卡即使带网关也不应压过物理网卡（如 VMware NAT 网关）
                if (isVirtual) score -= 60;

                list.Add(new NetworkCandidate(ni.Name, ip, mac, score));
            }
        }

        list.Sort((a, b) => b.Score.CompareTo(a.Score));
        if (list.Count == 0)
            list.Add(new NetworkCandidate("Localhost", "127.0.0.1", "", 0));
        return list;
    }

    /// <summary>校验地址当前确实可绑定（IP 仍在本机且端口可用），返回找到的空闲端口。</summary>
    public static bool CanBind(string ip, int startPort, out int port)
    {
        if (!IPAddress.TryParse(ip, out var addr))
        {
            port = startPort;
            return false;
        }
        for (int p = startPort; p < startPort + 50; p++)
        {
            try
            {
                using var listener = new TcpListener(addr, p);
                listener.Start();
                listener.Stop();
                port = p;
                return true;
            }
            catch (SocketException ex) when (ex.SocketErrorCode == SocketError.AddressAlreadyInUse)
            {
                // 端口被占用，试下一个
            }
            catch
            {
                // 地址不在本机或不可绑定，整个候选作废
                break;
            }
        }
        port = startPort;
        return false;
    }

    public static int FindFreePort(string ip, int startPort = 12000, int maxTries = 50)
    {
        var addr = IPAddress.TryParse(ip, out var parsed) ? parsed : IPAddress.Any;
        for (int port = startPort; port < startPort + maxTries; port++)
        {
            try
            {
                using var listener = new TcpListener(addr, port);
                listener.Start();
                listener.Stop();
                return port;
            }
            catch
            {
                // 端口占用，尝试下一个
            }
        }
        return startPort;
    }
}
