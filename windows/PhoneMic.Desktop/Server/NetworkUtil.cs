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

                int score = 0;
                if (hasGateway) score += 50;
                if (!isVirtual) score += 40;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Wireless80211) score += 20;
                else if (ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet) score += 15;
                if (ip.StartsWith("192.168.") || ip.StartsWith("10.") || ip.StartsWith("172.")) score += 10;

                list.Add(new NetworkCandidate(ni.Name, ip, mac, score));
            }
        }

        list.Sort((a, b) => b.Score.CompareTo(a.Score));
        if (list.Count == 0)
            list.Add(new NetworkCandidate("Localhost", "127.0.0.1", "", 0));
        return list;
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
