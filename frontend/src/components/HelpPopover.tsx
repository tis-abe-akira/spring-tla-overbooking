import { useEffect, useId, useRef, useState, type ReactNode } from 'react';

export interface HelpPopoverProps {
  readonly label: string;
  readonly title: string;
  readonly children: ReactNode;
  readonly tone?: 'light' | 'dark';
}

function hasNativePopoverSupport(): boolean {
  return (
    typeof HTMLElement !== 'undefined' &&
    typeof HTMLElement.prototype.showPopover === 'function'
  );
}

export function HelpPopover({
  label,
  title,
  children,
  tone = 'light',
}: HelpPopoverProps) {
  const popoverId = useId();
  const triggerRef = useRef<HTMLButtonElement>(null);
  const popoverRef = useRef<HTMLDivElement>(null);
  const [isOpen, setIsOpen] = useState(false);

  const nativePopoverSupported = hasNativePopoverSupport();

  useEffect(() => {
    const popoverEl = popoverRef.current;
    if (popoverEl === null || !nativePopoverSupported) {
      return;
    }

    function handleToggle(event: Event) {
      if ('newState' in event && typeof event.newState === 'string') {
        setIsOpen(event.newState === 'open');
      }
    }

    popoverEl.addEventListener('toggle', handleToggle);
    return () => {
      popoverEl.removeEventListener('toggle', handleToggle);
    };
  }, [nativePopoverSupported]);

  useEffect(() => {
    if (nativePopoverSupported || !isOpen) {
      return;
    }

    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        setIsOpen(false);
        triggerRef.current?.focus();
      }
    }

    function handleMouseDown(event: MouseEvent) {
      const target = event.target;
      if (!(target instanceof Node)) {
        return;
      }
      if (
        triggerRef.current?.contains(target) ||
        popoverRef.current?.contains(target)
      ) {
        return;
      }
      setIsOpen(false);
    }

    document.addEventListener('keydown', handleKeyDown);
    document.addEventListener('mousedown', handleMouseDown);
    return () => {
      document.removeEventListener('keydown', handleKeyDown);
      document.removeEventListener('mousedown', handleMouseDown);
    };
  }, [nativePopoverSupported, isOpen]);

  return (
    <span className="help-popover-anchor">
      <button
        ref={triggerRef}
        type="button"
        className={tone === 'dark' ? 'help-trigger help-trigger--dark' : 'help-trigger'}
        aria-label={label}
        aria-expanded={isOpen}
        aria-controls={popoverId}
        popoverTarget={nativePopoverSupported ? popoverId : undefined}
        onClick={nativePopoverSupported ? undefined : () => setIsOpen((open) => !open)}
      >
        <span className="help-trigger__glyph" aria-hidden="true">
          ?
        </span>
      </button>
      <div
        ref={popoverRef}
        id={popoverId}
        popover={nativePopoverSupported ? 'auto' : undefined}
        className="help-popover"
        role="region"
        aria-label={title}
        hidden={nativePopoverSupported ? undefined : !isOpen}
        data-fallback-open={!nativePopoverSupported && isOpen ? 'true' : undefined}
      >
        <p className="help-popover__title">{title}</p>
        <div className="help-popover__body">{children}</div>
      </div>
    </span>
  );
}
