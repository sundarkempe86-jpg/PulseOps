package io.pulseops.monitor;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.*;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpHead;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;

@Component
class Probe {
    record Result(boolean healthy, int latencyMs, Integer status) {}

    private final ExecutorService dns = new ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS,
        new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("probe-dns-", 0).factory());
    private final ScheduledThreadPoolExecutor deadlines =
        new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("probe-deadline").factory());

    Probe() { deadlines.setRemoveOnCancelPolicy(true); }

    Result check(String url) {
        long started = System.nanoTime();
        try {
            Target target = Target.parse(url);
            var lookup = dns.submit(() -> target.publicAddresses(InetAddress.getAllByName(target.host() + ".")));
            InetAddress[] pinned;
            try { pinned = lookup.get(2, TimeUnit.SECONDS); }
            finally { lookup.cancel(true); }

            var resolver = new DnsResolver() {
                @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                    return host.equalsIgnoreCase(target.host()) ? pinned.clone() : reject(host);
                }
                @Override public String resolveCanonicalHostname(String host) throws UnknownHostException {
                    resolve(host);
                    return host;
                }
                private InetAddress[] reject(String host) throws UnknownHostException { throw new UnknownHostException(host); }
            };

            // The connector receives only the vetted address. The original hostname remains for TLS and HTTP.
            var manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(resolver)
                .setConnectionFactory(ManagedHttpClientConnectionFactory.builder()
                    .http1Config(Http1Config.custom().setMaxHeaderCount(64).setMaxLineLength(8192).build())
                    .build())
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                    .setConnectTimeout(Timeout.ofSeconds(3)).setSocketTimeout(Timeout.ofSeconds(3)).build())
                .build();
            try (var client = HttpClients.custom().setConnectionManager(manager)
                    .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(Timeout.ofSeconds(3)).build())
                    .disableRedirectHandling().disableAutomaticRetries().disableCookieManagement().disableAuthCaching().build()) {
                var request = new HttpHead(target.uri());
                var deadline = deadlines.schedule(request::cancel, 5, TimeUnit.SECONDS);
                try {
                    return client.execute(request, response -> {
                        int status = response.getCode();
                        return new Result(status >= 200 && status < 300, elapsed(started), status);
                    });
                } finally {
                    deadline.cancel(false);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | ExecutionException | TimeoutException | IllegalArgumentException | RejectedExecutionException e) {
            // Transport and policy failures become unhealthy check results.
        }
        return new Result(false, elapsed(started), null);
    }

    private static int elapsed(long started) { return (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }

    @PreDestroy
    void stop() {
        dns.shutdownNow();
        deadlines.shutdownNow();
    }
}
