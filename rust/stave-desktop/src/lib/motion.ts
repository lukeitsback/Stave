export type DialogMotionVariant = 'modal' | 'palette' | 'sheet';

const activeDialogAnims = new WeakMap<Element, Animation>();
const closingGeneration = new WeakMap<Element, number>();

export function prefersReducedMotion(): boolean {
  return (
    typeof window !== 'undefined' &&
    typeof window.matchMedia === 'function' &&
    window.matchMedia('(prefers-reduced-motion: reduce)').matches
  );
}

function nextGeneration(el: Element): number {
  const next = (closingGeneration.get(el) ?? 0) + 1;
  closingGeneration.set(el, next);
  return next;
}

export function cancelDialogAnimation(el: HTMLDialogElement): void {
  nextGeneration(el);
  el.classList.remove('is-closing');
  const prev = activeDialogAnims.get(el);
  if (prev) {
    prev.cancel();
    activeDialogAnims.delete(el);
  }
}

function keyframesForVariant(variant: DialogMotionVariant): [Keyframe, Keyframe] {
  switch (variant) {
    case 'palette':
      return [
        { opacity: 0, transform: 'translateY(-10px) scale(0.98)' },
        { opacity: 1, transform: 'translateY(0) scale(1)' },
      ];
    case 'sheet':
      return [
        { opacity: 0, transform: 'translateY(24px) scale(0.985)' },
        { opacity: 1, transform: 'translateY(0) scale(1)' },
      ];
    case 'modal':
    default:
      return [
        { opacity: 0, transform: 'translateY(8px) scale(0.96)' },
        { opacity: 1, transform: 'translateY(0) scale(1)' },
      ];
  }
}

const EASING_EDITORIAL = 'cubic-bezier(0.22, 1, 0.36, 1)';

export function animateDialogOpen(
  el: HTMLDialogElement,
  variant: DialogMotionVariant,
): void {
  cancelDialogAnimation(el);
  if (prefersReducedMotion() || typeof el.animate !== 'function') {
    return;
  }
  const duration = variant === 'sheet' ? 260 : variant === 'palette' ? 160 : 200;
  const anim = el.animate(keyframesForVariant(variant), {
    duration,
    easing: EASING_EDITORIAL,
    fill: 'none',
  });
  activeDialogAnims.set(el, anim);
  anim.onfinish = () => {
    if (activeDialogAnims.get(el) === anim) {
      activeDialogAnims.delete(el);
    }
  };
  anim.oncancel = () => {
    if (activeDialogAnims.get(el) === anim) {
      activeDialogAnims.delete(el);
    }
  };
}

export function animateDialogClose(
  el: HTMLDialogElement,
  variant: DialogMotionVariant,
  onDone: () => void,
): void {
  if (el.classList.contains('is-closing')) {
    cancelDialogAnimation(el);
    onDone();
    return;
  }
  const gen = nextGeneration(el);
  const prev = activeDialogAnims.get(el);
  if (prev) {
    prev.cancel();
    activeDialogAnims.delete(el);
  }
  if (prefersReducedMotion() || typeof el.animate !== 'function') {
    el.classList.remove('is-closing');
    onDone();
    return;
  }
  el.classList.add('is-closing');
  const [openStart, openEnd] = keyframesForVariant(variant);
  const duration = variant === 'sheet' ? 200 : 150;
  const anim = el.animate([openEnd, openStart], {
    duration,
    easing: EASING_EDITORIAL,
    fill: 'forwards',
  });
  activeDialogAnims.set(el, anim);
  anim.onfinish = () => {
    if (closingGeneration.get(el) !== gen) return;
    activeDialogAnims.delete(el);
    el.classList.remove('is-closing');
    onDone();
  };
  anim.oncancel = () => {
    if (activeDialogAnims.get(el) === anim) {
      activeDialogAnims.delete(el);
    }
  };
}
