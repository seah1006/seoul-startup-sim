import { it, expect } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { SellButton } from '../components/GameMilestones';
import type { GameState } from '../api/types';

// Modern Web Guidance(dialog): 확인창은 role/aria-modal 흉내가 아닌 네이티브 <dialog>여야 한다.
it('매각 확인은 네이티브 모달로 열리고 취소로 닫힌다', () => {
  const game = { gameId: 'g', version: 1, currentTurn: 5 } as unknown as GameState;
  render(<SellButton game={game} onGame={() => {}} />);
  fireEvent.click(screen.getByRole('button', { name: '가게 매각하고 은퇴' }));
  const dialog = screen.getByRole('dialog', { name: '가게를 매각하고 은퇴할까요?' });
  expect(dialog.tagName).toBe('DIALOG');
  expect(dialog).not.toHaveAttribute('aria-modal');
  expect(screen.getByRole('button', { name: '매각 확정' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '취소' }));
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
});
