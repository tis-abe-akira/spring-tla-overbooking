import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it } from 'vitest';
import { HelpPopover } from './HelpPopover';

const originalShowPopover = Object.getOwnPropertyDescriptor(
  HTMLElement.prototype,
  'showPopover',
);

afterEach(() => {
  if (originalShowPopover !== undefined) {
    Object.defineProperty(HTMLElement.prototype, 'showPopover', originalShowPopover);
  } else {
    Reflect.deleteProperty(HTMLElement.prototype, 'showPopover');
  }
});

describe('HelpPopover', () => {
  it('opens on trigger click, toggles aria-expanded, and closes on second click, Escape, and outside click', async () => {
    const user = userEvent.setup();

    render(
      <div>
        <HelpPopover label="不変条件の説明を表示" title="不変条件 (WithinAllowedLimit)">
          <p>reservedCount &lt;= capacity + overbookingLimit を維持します。</p>
        </HelpPopover>
        <button type="button">外側のボタン</button>
      </div>,
    );

    const trigger = screen.getByRole('button', { name: '不変条件の説明を表示' });
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
    expect(
      screen.queryByRole('region', { name: '不変条件 (WithinAllowedLimit)' }),
    ).not.toBeInTheDocument();

    // Open on click
    await user.click(trigger);
    expect(trigger).toHaveAttribute('aria-expanded', 'true');
    const region = screen.getByRole('region', { name: '不変条件 (WithinAllowedLimit)' });
    expect(region).toBeVisible();
    expect(region).toHaveTextContent('reservedCount <= capacity + overbookingLimit を維持します。');

    // Close on second click
    await user.click(trigger);
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
    expect(
      screen.queryByRole('region', { name: '不変条件 (WithinAllowedLimit)' }),
    ).not.toBeInTheDocument();

    // Re-open and close on Escape (restores focus to trigger)
    await user.click(trigger);
    expect(trigger).toHaveAttribute('aria-expanded', 'true');
    await user.keyboard('{Escape}');
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
    expect(trigger).toHaveFocus();

    // Re-open and close on outside click
    await user.click(trigger);
    expect(trigger).toHaveAttribute('aria-expanded', 'true');
    await user.click(screen.getByRole('button', { name: '外側のボタン' }));
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
  });

  it('wires native popover="auto" and popoverTarget and syncs aria-expanded on native toggle events', () => {
    Object.defineProperty(HTMLElement.prototype, 'showPopover', {
      configurable: true,
      writable: true,
      value: () => undefined,
    });

    const { container } = render(
      <HelpPopover label="仕組みを表示" title="楽観ロック (CAS)">
        <p>version と上限を原子更新で検証します。</p>
      </HelpPopover>,
    );

    const trigger = screen.getByRole('button', { name: '仕組みを表示' });
    const popoverEl = container.querySelector('.help-popover');
    expect(popoverEl).not.toBeNull();
    expect(popoverEl).toHaveAttribute('popover', 'auto');
    expect(trigger).toHaveAttribute('popovertarget', popoverEl?.id);
    expect(trigger).toHaveAttribute('aria-expanded', 'false');

    const openEvent = new Event('toggle');
    Object.defineProperty(openEvent, 'newState', { value: 'open' });
    act(() => {
      popoverEl?.dispatchEvent(openEvent);
    });
    expect(trigger).toHaveAttribute('aria-expanded', 'true');

    const closeEvent = new Event('toggle');
    Object.defineProperty(closeEvent, 'newState', { value: 'closed' });
    act(() => {
      popoverEl?.dispatchEvent(closeEvent);
    });
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
  });
});
