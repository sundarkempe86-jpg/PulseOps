package io.pulseops.monitor;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

record Target(URI uri, String host) {
    private static final Pattern DNS_NAME = Pattern.compile(
        "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}");

    static Target parse(String value) {
        URI uri = URI.create(value);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean https = "https".equalsIgnoreCase(uri.getScheme());
        boolean http = "http".equalsIgnoreCase(uri.getScheme());
        if ((!https && !http) || host.length() > 253 || !DNS_NAME.matcher(host).matches()
                || uri.toASCIIString().length() > 1000 || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null || uri.getRawQuery() != null
                || (uri.getPort() != -1 && uri.getPort() != (https ? 443 : 80))) {
            throw new IllegalArgumentException("Enter a public HTTP(S) DNS URL on its default port, without credentials, query or fragment");
        }
        return new Target(uri, host);
    }

    InetAddress[] publicAddresses(InetAddress[] answers) throws UnknownHostException {
        InetAddress[] ipv4 = Arrays.stream(answers).filter(Inet4Address.class::isInstance).toArray(InetAddress[]::new);
        if (ipv4.length == 0 || Arrays.stream(ipv4).anyMatch(address -> !isPublicV4(address))) {
            throw new UnknownHostException("No permitted public IPv4 answer");
        }
        return new InetAddress[] { ipv4[0] };
    }

    private static boolean isPublicV4(InetAddress address) {
        byte[] bytes = address.getAddress();
        int a = Byte.toUnsignedInt(bytes[0]);
        int b = Byte.toUnsignedInt(bytes[1]);
        int c = Byte.toUnsignedInt(bytes[2]);

        // Exclude private, shared, link-local, documentation, benchmarking and other special-use blocks.
        return !(a == 0 || a == 10 || a == 127 || a >= 224
            || a == 100 && b >= 64 && b <= 127
            || a == 169 && b == 254
            || a == 168 && b == 63 && c == 129
            || a == 172 && b >= 16 && b <= 31
            || a == 192 && (b == 168 || b == 0 && (c == 0 || c == 2)
                || b == 88 && c == 99 || b == 31 && c == 196 || b == 52 && c == 193 || b == 175 && c == 48)
            || a == 198 && (b == 18 || b == 19 || b == 51 && c == 100)
            || a == 203 && b == 0 && c == 113);
    }
}
