import { StrictMode, useCallback, useEffect, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { Activity, ArrowRight, BellRing, ChartNoAxesCombined, CircleCheck, Gauge, LayoutDashboard, LogOut, Plus, Radar, RefreshCw, Server, Shield, Trash2, Users } from 'lucide-react';
import { api, ApiError } from './api';
import { chartHours, summarize } from './model';
import type { Dashboard, Hour, Session } from './model';
import './styles.css';

function Brand() {
  return <div className="flex items-center gap-3 font-bold text-xl tracking-tight">
    <span className="brand-mark"><Activity size={22} aria-hidden="true" /></span> PulseOps
  </div>;
}

function Auth({ onSession }: { onSession: (session: Session) => void }) {
  const [register, setRegister] = useState(false);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = Object.fromEntries(new FormData(event.currentTarget));
    setBusy(true);
    setError('');
    try { onSession(await api<Session>(register ? '/auth/register' : '/auth/login', { method: 'POST', data })); }
    catch (err) { setError(err instanceof Error ? err.message : 'The request failed.'); }
    finally { setBusy(false); }
  }
  return <main className="auth-shell">
    <div className="auth-story">
      <Brand />
      <div className="auth-message">
        <Radar size={50} strokeWidth={1.2} aria-hidden="true" />
        <h1>Know when your<br />services go down.</h1>
        <p>Monitor public endpoints, track availability, and manage incidents from one workspace.</p>
      </div>
      <div className="flex items-center gap-2 text-sm opacity-75"><Shield size={16} /> Private workspaces</div>
    </div>
    <div className="auth-panel">
      <form className="auth-form" onSubmit={submit}>
        <h2>{register ? 'Create a workspace' : 'Sign in to PulseOps'}</h2>
        <p>{register ? 'Choose the workspace name your team will use to sign in.' : 'Enter your workspace name and account details.'}</p>
        <label>Workspace<input name="workspace" autoComplete="organization" placeholder="my-team" pattern="[a-z0-9][a-z0-9\-]{2,39}" required /></label>
        <label>Email<input name="email" type="email" maxLength={254} autoComplete="username" placeholder="you@company.com" required /></label>
        <label>Password<input name="password" type="password" minLength={12} maxLength={72}
          autoComplete={register ? 'new-password' : 'current-password'} required /></label>
        {register && <small>At least 12 characters and at most 72 UTF-8 bytes.</small>}
        {error && <p role="alert" className="error">{error}</p>}
        <button className="button primary justify-between" disabled={busy}>{busy ? 'Please wait…' : register ? 'Create workspace' : 'Sign in'}<ArrowRight size={17} /></button>
        <button className="text-link self-start" type="button" disabled={busy}
          onClick={() => { setRegister(!register); setError(''); }}>
          {register ? 'Already have an account? Sign in' : 'New to PulseOps? Create a workspace'}
        </button>
      </form>
    </div>
  </main>;
}

const time = (value: string) => new Date(value).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' });
const stateLabels = { UP: 'Operational', DOWN: 'Down', PENDING: 'Pending', OPEN: 'Open', ACKNOWLEDGED: 'Acknowledged', RESOLVED: 'Resolved' };

function Badge({ state }: { state: keyof typeof stateLabels }) {
  return <span className={'badge badge-' + state.toLowerCase()}><span />{stateLabels[state]}</span>;
}

function Metric({ label, value, note, icon }: { label: string; value: string; note: string; icon: ReactNode }) {
  return <article className="card metric">
    <div className="flex items-center justify-between gap-2"><h2>{label}</h2><span className="metric-icon">{icon}</span></div>
    <strong>{value}</strong><p>{note}</p>
  </article>;
}

function Availability({ hours }: { hours: Hour[] }) {
  return <section className="card overflow-hidden" aria-labelledby="trend-title">
    <div className="section-head"><div><h2 id="trend-title">Availability</h2><p>Hourly check success over the last 24 hours</p></div><ChartNoAxesCombined size={21} aria-hidden="true" /></div>
    <div className="chart" aria-label="Hourly availability">
      {chartHours(hours).map(({ time, result }) => {
        const rate = result ? Math.round(100 * result.successful / result.checks) : null;
        const label = new Date(time).toLocaleString() + (rate === null ? ' · No checks' : ' · ' + rate + '% successful');
        return <div key={time} title={label} aria-label={label} role="img" className={'chart-slot ' + (rate === null ? 'chart-empty' : '')}>
          {rate !== null && <span style={{ height: Math.max(rate, 5) + '%' }} className={rate === 100 ? 'healthy' : 'unhealthy'} />}
        </div>;
      })}
    </div>
    <div className="chart-footer"><span>24 hours ago</span><span>Now</span></div>
  </section>;
}

const pages = [
  { label: 'Overview', icon: LayoutDashboard },
  { label: 'Monitors', icon: Server },
  { label: 'Incidents', icon: BellRing },
  { label: 'Team', icon: Users },
] as const;
type Page = typeof pages[number]['label'];

function Workspace({ session, onExit }: { session: Session; onExit: () => void }) {
  const [page, setPage] = useState<Page>('Overview');
  const [data, setData] = useState<Dashboard | null>(null);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [pending, setPending] = useState(false);
  const [adding, setAdding] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState<string | null>(null);
  const owner = session.role === 'OWNER';

  const handleError = useCallback((err: unknown) => {
    if (err instanceof ApiError && err.status === 401) onExit();
    else setError(err instanceof Error ? err.message : 'The request failed.');
  }, [onExit]);

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const response = await api<Dashboard>('/dashboard', { token: session.token, signal });
      if (!signal?.aborted) setData(response);
    } catch (err) {
      if (!signal?.aborted) handleError(err);
    }
  }, [handleError, session.token]);

  useEffect(() => {
    const initial = new AbortController();
    let timer: number;
    async function poll() {
      await load(initial.signal);
      if (!initial.signal.aborted) timer = window.setTimeout(poll, 10000);
    }
    void poll();
    return () => { initial.abort(); window.clearTimeout(timer); };
  }, [load]);

  async function mutate(path: string, method: string, body?: object) {
    setPending(true);
    setError('');
    setNotice('');
    try {
      await api(path, { token: session.token, method, data: body });
      await load();
      return true;
    } catch (err) { handleError(err); return false; }
    finally { setPending(false); }
  }

  async function addMonitor(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (await mutate('/monitors', 'POST', Object.fromEntries(new FormData(event.currentTarget)))) {
      setAdding(false);
      setNotice('Monitor added. The first check will run shortly.');
    }
  }

  async function addMember(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    if (await mutate('/auth/members', 'POST', Object.fromEntries(new FormData(form)))) {
      form.reset();
      setNotice('Operator added.');
    }
  }

  const monitors = data?.monitors ?? [];
  const incidents = data?.incidents ?? [];
  const active = incidents.filter(incident => incident.state !== 'RESOLVED');
  const summary = summarize(data?.hours ?? []);

  return <div className="workspace">
    <aside className="sidebar">
      <Brand />
      <div className="tenant"><div className="tenant-avatar">{session.workspace.slice(0, 2).toUpperCase()}</div>
        <div className="min-w-0"><strong className="block truncate">{session.workspace}</strong><span>{owner ? 'Owner' : 'Operator'}</span></div>
      </div>
      <nav aria-label="Workspace">{pages.filter(item => item.label !== 'Team' || owner).map(({ label, icon: Icon }) =>
        <button key={label} type="button" aria-current={page === label ? 'page' : undefined} onClick={() => {
          setPage(label); setError(''); setNotice(''); setAdding(false); setConfirmDelete(null);
        }}><Icon size={18} />{label}</button>)}</nav>
      <button className="signout" type="button" onClick={onExit}><LogOut size={18} /> Sign out</button>
    </aside>
    <main className="workspace-main">
      <header className="page-head">
        <div><h1>{page === 'Overview' ? 'Reliability overview' : page}</h1>
        <p>{{
          Overview: 'Track endpoint health and respond to incidents.',
          Monitors: 'Manage the public endpoints PulseOps checks.',
          Incidents: 'Review outages from detection through recovery.',
          Team: 'Give operators access to this workspace.',
        }[page]}</p></div>
        <div className="flex flex-wrap items-center gap-2">
          <button type="button" className="button secondary" onClick={() => { setError(''); void load(); }}><RefreshCw size={16} /> Refresh</button>
          {(page === 'Overview' || page === 'Monitors') && <button type="button" className="button primary" onClick={() => { setAdding(!adding); setError(''); }}><Plus size={17} /> Add monitor</button>}
        </div>
      </header>

      {error && <p role="alert" className="error">{error}</p>}
      {notice && <p role="status" className="notice">{notice}</p>}
      {adding && <form className="card inline-form" onSubmit={addMonitor}>
        <div><h2>Add a monitor</h2><p>Use a public HTTP or HTTPS URL without a query or credentials.</p></div>
        <label>Name<input name="name" maxLength={80} placeholder="Public API" autoFocus required /></label>
        <label>Health URL<input name="url" type="url" maxLength={1000} placeholder="https://example.com/" required /></label>
        <div className="flex flex-wrap gap-2"><button className="button primary" disabled={pending}>Save monitor</button>
        <button className="button secondary" type="button" disabled={pending} onClick={() => setAdding(false)}>Cancel</button></div>
      </form>}

      {page === 'Overview' && <>
        <div className="metrics">
          <Metric label="Availability" value={summary.uptime === null ? '—' : summary.uptime.toFixed(1) + '%'} note={summary.checks + ' checks in the last 24 hours'} icon={<CircleCheck size={18} />} />
          <Metric label="Avg. response" value={summary.latency === null ? '—' : summary.latency + ' ms'} note="Successful checks only" icon={<Gauge size={18} />} />
          <Metric label="Active incidents" value={data ? String(active.length) : '—'} note="Open or acknowledged" icon={<BellRing size={18} />} />
          <Metric label="Monitors up" value={data ? monitors.filter(m => m.state === 'UP').length + ' / ' + monitors.length : '—'} note="Most recent check per monitor" icon={<Activity size={18} />} />
        </div>
        <Availability hours={data?.hours ?? []} />
      </>}

      {(page === 'Overview' || page === 'Monitors') && <section className="card" aria-labelledby="monitors-title">
        <div className="section-head"><div><h2 id="monitors-title">Endpoint health</h2><p>Latest state for each monitor</p></div><Server size={20} /></div>
        {monitors.length ? <div className="table-wrap"><table><thead><tr><th>Monitor</th><th>Endpoint</th><th>Status</th>{owner && <th>Action</th>}</tr></thead>
          <tbody>{monitors.map(monitor => <tr key={monitor.id}><td className="font-semibold">{monitor.name}</td><td className="break-all">{monitor.url}</td>
            <td><Badge state={monitor.state} /></td>
            {owner && <td>{confirmDelete === monitor.id ? <div className="flex flex-wrap gap-2">
              <button className="text-link danger" type="button" disabled={pending} onClick={async () => {
                if (await mutate('/monitors/' + monitor.id, 'DELETE')) { setConfirmDelete(null); setNotice('Monitor and its history removed.'); }
              }}>Remove with history</button><button type="button" className="text-link" onClick={() => setConfirmDelete(null)}>Cancel</button>
            </div> : <button type="button" className="icon-button" aria-label={'Remove ' + monitor.name} onClick={() => setConfirmDelete(monitor.id)}><Trash2 size={17} /></button>}</td>}
          </tr>)}</tbody></table></div> : <p className="empty">{data ? 'Add a monitor to start collecting health data.' : error ? 'Monitor data is unavailable.' : 'Loading monitors…'}</p>}
      </section>}

      {(page === 'Overview' || page === 'Incidents') && <section className="card" aria-labelledby="incidents-title">
        <div className="section-head"><div><h2 id="incidents-title">Incident history</h2><p>Incidents open after two failed checks and resolve on recovery.</p></div><BellRing size={20} /></div>
        {incidents.length ? <div className="table-wrap"><table><thead><tr><th>Monitor</th><th>State</th><th>Opened</th><th>Acknowledged</th><th>Resolved</th><th>Action</th></tr></thead>
          <tbody>{(page === 'Overview' ? incidents.slice(0, 5) : incidents).map(incident => <tr key={incident.id}>
            <td className="font-semibold">{incident.monitor}</td><td><Badge state={incident.state} /></td><td>{time(incident.openedAt)}</td>
            <td>{incident.acknowledgedAt ? time(incident.acknowledgedAt) : '—'}</td>
            <td>{incident.resolvedAt ? time(incident.resolvedAt) : '—'}</td>
            <td>{incident.state === 'OPEN' && <button type="button" className="text-link" disabled={pending}
              onClick={() => void mutate('/incidents/' + incident.id + '/acknowledge', 'POST')}>Acknowledge</button>}</td>
          </tr>)}</tbody></table></div> : <p className="empty">{data ? 'No incidents recorded.' : error ? 'Incident data is unavailable.' : 'Loading incidents…'}</p>}
      </section>}

      {page === 'Team' && owner && <form className="card inline-form" onSubmit={addMember}>
        <div><h2>Add an operator</h2><p>Operators can add monitors and acknowledge incidents.</p></div>
        <label>Email<input name="email" type="email" autoComplete="off" maxLength={254} required /></label>
        <label>Password<input name="password" type="password" autoComplete="new-password" minLength={12} maxLength={72} required /></label>
        <button className="button primary self-start" disabled={pending}>Add operator</button>
      </form>}
    </main>
  </div>;
}

function App() {
  const [session, setSession] = useState<Session | null>(null);
  const signOut = useCallback(() => setSession(null), []);
  return session ? <Workspace session={session} onExit={signOut} /> : <Auth onSession={setSession} />;
}

createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>);
