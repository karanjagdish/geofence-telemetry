import { useState } from 'react';
import type { FormEvent } from 'react';
import { ShieldAlert } from 'lucide-react';
import { useAuth } from '../../context/useAuth';
import { ApiError } from '../../services/apiClient';
import { isMockModeEnabled } from '../../services/mockAdapter';
import styles from './LoginPage.module.css';

export function LoginPage() {
  const { login, sessionNotice, clearSessionNotice } = useAuth();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const mockEnabled = isMockModeEnabled();

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setErrorMessage(null);
    clearSessionNotice();

    const trimmedUser = username.trim();
    if (!trimmedUser || !password) {
      setErrorMessage('Enter both username and password.');
      return;
    }

    setSubmitting(true);
    try {
      await login({ username: trimmedUser, password });
    } catch (err: unknown) {
      if (err instanceof ApiError) {
        setErrorMessage(err.problem.detail ?? err.problem.title);
      } else {
        setErrorMessage('Unable to reach authentication service. Check connection and retry.');
      }
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <main className={styles.page}>
      <section className={styles.card} aria-labelledby="login-heading">
        <header className={styles.header}>
          <div className={styles.badge}>
            <ShieldAlert size={20} aria-hidden="true" />
            <span>Geofence Telemetry Console</span>
          </div>
          <h1 id="login-heading" className={styles.title}>
            Operator Sign In
          </h1>
          <p className={styles.subtitle}>
            Authenticate with your station credentials to monitor Pacific assets and restricted
            zones.
          </p>
        </header>

        {sessionNotice && (
          <div className={styles.notice} role="status">
            {sessionNotice}
          </div>
        )}

        {errorMessage && (
          <div className={styles.error} role="alert">
            {errorMessage}
          </div>
        )}

        <form className={styles.form} onSubmit={handleSubmit} noValidate>
          <div className={styles.field}>
            <label htmlFor="username" className={styles.label}>
              Username
            </label>
            <input
              id="username"
              name="username"
              type="text"
              autoComplete="username"
              required
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              className={styles.input}
              placeholder="op01"
              disabled={submitting}
            />
          </div>

          <div className={styles.field}>
            <label htmlFor="password" className={styles.label}>
              Password
            </label>
            <input
              id="password"
              name="password"
              type="password"
              autoComplete="current-password"
              required
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              className={styles.input}
              disabled={submitting}
            />
          </div>

          <button
            type="submit"
            className={styles.submitButton}
            disabled={submitting}
            aria-busy={submitting}
          >
            {submitting ? 'Signing in…' : 'Sign In'}
          </button>
        </form>

        {mockEnabled && (
          <p className={styles.mockHint}>
            Dev mock mode active (<code>VITE_USE_MOCKS=true</code>). Try <code>op01</code> or{' '}
            <code>sup01</code> with any non-empty password.
          </p>
        )}
      </section>
    </main>
  );
}
