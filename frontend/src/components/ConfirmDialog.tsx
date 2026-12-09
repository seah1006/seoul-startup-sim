import { useId, useLayoutEffect, useRef } from 'react';
import type { ReactNode } from 'react';

/**
 * 되돌릴 수 없는 작업을 확인하는 네이티브 모달.
 * showModal()이 포커스 가두기, Esc 닫기, 뒤 화면 비활성화(inert), 닫힌 뒤 포커스 복귀를
 * 브라우저 기본 동작으로 처리하므로 role/aria-modal이나 수동 포커스 트랩을 두지 않는다.
 * 처리 중(busy)에는 Esc로 닫히지 않는다.
 */
export function ConfirmDialog({
  title,
  busy = false,
  onClose,
  children,
}: {
  title: string;
  busy?: boolean;
  onClose: () => void;
  children: ReactNode;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const heading = useId();
  // 레이아웃 이펙트 정리는 DOM에서 빠지기 전에 실행되어, close()가 브라우저의 포커스 복귀를 일으킨다.
  useLayoutEffect(() => {
    const node = dialog.current;
    node?.showModal();
    return () => {
      if (node?.open) node.close();
    };
  }, []);
  return (
    <dialog
      ref={dialog}
      className="confirm-dialog"
      aria-labelledby={heading}
      onCancel={(e) => {
        e.preventDefault();
        if (!busy) onClose();
      }}
    >
      <h2 id={heading}>{title}</h2>
      {children}
    </dialog>
  );
}
