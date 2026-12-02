package io.pulseops.monitor;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class TargetTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "file:///tmp/item", "https://localhost/", "http://127.0.0.1/", "http://[::1]/",
        "https://example.com:8080/", "https://example.com:80/", "https://user@example.com/",
        "https://example.com/?secret=x", "https://example.com/#x"
    })
    void rejectsDisallowedUrls(String url) {
        assertThatIllegalArgumentException().isThrownBy(() -> Target.parse(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "0.0.0.1", "10.0.0.1", "100.64.0.1", "127.0.0.1", "169.254.1.1", "172.16.1.1",
        "192.168.1.1", "192.0.2.12", "198.19.1.1", "198.51.100.1", "203.0.113.1", "224.0.0.1"
    })
    void rejectsNonPublicAnswersEvenAlongsidePublicAnswers(String value) throws Exception {
        Target target = Target.parse("https://example.com/health");
        InetAddress[] answers = { InetAddress.getByName("8.8.8.8"), InetAddress.getByName(value) };
        assertThatExceptionOfType(UnknownHostException.class).isThrownBy(() -> target.publicAddresses(answers));
    }

    @Test
    void pinsASingleApprovedAddressAndDoesNotUseIpv6() throws Exception {
        Target target = Target.parse("https://example.com:443/health");
        InetAddress v4 = InetAddress.getByName("8.8.8.8");
        InetAddress v6 = InetAddress.getByName("2001:4860:4860::8888");
        assertThat(target.publicAddresses(new InetAddress[]{v6, v4})).containsExactly(v4);
        assertThatExceptionOfType(UnknownHostException.class)
            .isThrownBy(() -> target.publicAddresses(new InetAddress[]{v6}));
    }
}
