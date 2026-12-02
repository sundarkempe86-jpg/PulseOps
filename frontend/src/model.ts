export type Session = { token: string; workspace: string; role: 'OWNER' | 'OPERATOR' };
export type Monitor = { id: string; name: string; url: string; state: 'UP' | 'DOWN' | 'PENDING' };
export type Incident = {
  id: string; monitor: string; state: 'OPEN' | 'ACKNOWLEDGED' | 'RESOLVED';
  openedAt: string; acknowledgedAt: string | null; resolvedAt: string | null;
};
export type Hour = { hour: string; checks: number; successful: number; latencyMs: number };
export type Dashboard = { monitors: Monitor[]; incidents: Incident[]; hours: Hour[] };

export function summarize(hours: Hour[]) {
  const checks = hours.reduce((total, hour) => total + hour.checks, 0);
  const successful = hours.reduce((total, hour) => total + hour.successful, 0);
  const latency = hours.reduce((total, hour) => total + hour.latencyMs * hour.successful, 0);
  return { checks, uptime: checks ? (successful / checks) * 100 : null, latency: successful ? Math.round(latency / successful) : null };
}

export function chartHours(hours: Hour[], now = Date.now()) {
  const duration = 3_600_000;
  const end = Math.floor(now / duration) * duration;
  const values = new Map(hours.map(hour => [Date.parse(hour.hour), hour]));
  // The first and last buckets can each cover a partial UTC hour in a rolling 24-hour window.
  return Array.from({ length: 25 }, (_, i) => {
    const time = end - (24 - i) * duration;
    return { time, result: values.get(time) };
  });
}
