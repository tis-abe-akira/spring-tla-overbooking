import { BACKENDS } from '../lib/overbooking';

export function Footer() {
  return (
    <footer className="footer">
      <div className="container footer__inner">
        <span className="footer__brand">overbooking-lab</span>
        <div className="footer__meta">
          <span>Invariant: reservedCount &lt;= capacity + overbookingLimit</span>
          <span>naive :{BACKENDS.naive.port}</span>
          <span>guarded :{BACKENDS.guarded.port}</span>
        </div>
      </div>
    </footer>
  );
}
