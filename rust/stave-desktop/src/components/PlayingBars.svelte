<script lang="ts">
  interface Props {
    playing?: boolean;
    color?: string;
    size?: number;
  }

  let { playing = true, color = 'currentColor', size = 12 }: Props = $props();
</script>

<span
  class={['playing-eq', playing && 'is-playing']}
  style:--eq-size="{size}px"
  style:--eq-color={color}
  aria-hidden="true"
>
  <span class="bar b1"></span>
  <span class="bar b2"></span>
  <span class="bar b3"></span>
</span>

<style>
  .playing-eq {
    display: inline-flex;
    align-items: flex-end;
    justify-content: center;
    gap: var(--stave-space-0-5);
    inline-size: var(--eq-size);
    block-size: var(--eq-size);
    flex-shrink: 0;
  }

  .bar {
    inline-size: 2.5px;
    block-size: 100%;
    border-radius: 1.5px;
    background-color: var(--eq-color);
    transform-origin: bottom center;
    transform: scaleY(0.32);
  }

  .bar.b2 {
    transform: scaleY(0.62);
  }

  .bar.b3 {
    transform: scaleY(0.45);
  }

  @media (prefers-reduced-motion: no-preference) {
    .playing-eq.is-playing .bar.b1 {
      animation: eq-bounce-1 720ms ease-in-out infinite alternate;
    }

    .playing-eq.is-playing .bar.b2 {
      animation: eq-bounce-2 560ms ease-in-out infinite alternate;
    }

    .playing-eq.is-playing .bar.b3 {
      animation: eq-bounce-3 660ms ease-in-out infinite alternate;
    }
  }

  @keyframes eq-bounce-1 {
    from {
      transform: scaleY(0.28);
    }
    to {
      transform: scaleY(0.95);
    }
  }

  @keyframes eq-bounce-2 {
    from {
      transform: scaleY(0.85);
    }
    to {
      transform: scaleY(0.3);
    }
  }

  @keyframes eq-bounce-3 {
    from {
      transform: scaleY(0.35);
    }
    to {
      transform: scaleY(0.82);
    }
  }
</style>
