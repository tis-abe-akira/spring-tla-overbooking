export function Footer() {
  return (
    <footer className="footer">
      <div className="container footer__inner">
        <span className="footer__text numeric">
          overbooking-lab · reservedCount &lt;= capacity + overbookingLimit
        </span>
      </div>
    </footer>
  );
}
