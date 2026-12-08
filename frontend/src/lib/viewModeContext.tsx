import { createContext, useContext, useState, type ReactNode } from 'react';
import { isViewMode, type ViewMode } from './overbooking';

interface ViewModeContextValue {
  readonly viewMode: ViewMode;
  readonly setViewMode: (mode: ViewMode) => void;
}

const ViewModeContext = createContext<ViewModeContextValue | null>(null);

function readInitialModeFromUrl(): ViewMode {
  if (typeof window === 'undefined') {
    return 'compare';
  }
  const param = new URLSearchParams(window.location.search).get('mode');
  return isViewMode(param) ? param : 'compare';
}

export function ViewModeProvider({
  initialMode,
  children,
}: {
  readonly initialMode?: ViewMode;
  readonly children: ReactNode;
}) {
  const [viewMode, setViewMode] = useState<ViewMode>(() => initialMode ?? readInitialModeFromUrl());

  return (
    <ViewModeContext.Provider value={{ viewMode, setViewMode }}>
      {children}
    </ViewModeContext.Provider>
  );
}

export function useViewMode(): ViewModeContextValue {
  const context = useContext(ViewModeContext);
  if (context === null) {
    throw new Error('useViewMode must be used within ViewModeProvider');
  }
  return context;
}
