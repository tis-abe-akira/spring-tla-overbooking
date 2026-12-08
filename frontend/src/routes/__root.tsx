import { Outlet, createRootRoute } from '@tanstack/react-router';
import { Footer } from '../components/Footer';
import { TopNav } from '../components/TopNav';
import { ViewModeProvider, useViewMode } from '../lib/viewModeContext';

function RootShell() {
  const { viewMode, setViewMode } = useViewMode();

  return (
    <>
      <TopNav viewMode={viewMode} onChangeViewMode={setViewMode} />
      <main className="page-main">
        <div className="container">
          <Outlet />
        </div>
      </main>
      <Footer />
    </>
  );
}

export const Route = createRootRoute({
  component: () => (
    <ViewModeProvider>
      <RootShell />
    </ViewModeProvider>
  ),
});
