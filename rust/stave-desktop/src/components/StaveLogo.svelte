<script lang="ts">
  interface Props {
    size?: number;
    showWordmark?: boolean;
  }

  let { size = 28, showWordmark = false }: Props = $props();
</script>

<span class="stave-brand" style:--logo-size="{size}px">
  <svg
    class="stave-mark"
    width={size}
    height={size}
    viewBox="0 0 100 100"
    fill="currentColor"
    aria-hidden="true"
  >
    <path d="M 34.25,16.5 H 77.75 A 4.25,4.25 0 0 1 77.75,25 H 34.25 A 4.25,4.25 0 0 1 34.25,16.5 Z" />
    <path d="M 22.25,31.25 H 55.75 A 4.25,4.25 0 0 1 55.75,39.75 H 22.25 A 4.25,4.25 0 0 1 22.25,31.25 Z" />
    <path d="M 30.25,45.75 H 69.75 A 4.25,4.25 0 0 1 69.75,54.25 H 30.25 A 4.25,4.25 0 0 1 30.25,45.75 Z" />
    <path d="M 44.25,60.25 H 77.75 A 4.25,4.25 0 0 1 77.75,68.75 H 44.25 A 4.25,4.25 0 0 1 44.25,60.25 Z" />
    <path d="M 22.25,75 H 65.75 A 4.25,4.25 0 0 1 65.75,83.5 H 22.25 A 4.25,4.25 0 0 1 22.25,75 Z" />
    <path d="M 69,35.5 A 6.5,6.5 0 1 0 82,35.5 A 6.5,6.5 0 1 0 69,35.5 Z" />
    <path d="M 18,64.5 A 6.5,6.5 0 1 0 31,64.5 A 6.5,6.5 0 1 0 18,64.5 Z" />
  </svg>
  {#if showWordmark}
    <span class="stave-wordmark">stave</span>
  {/if}
</span>

<style>
  .stave-brand {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-2);
    color: var(--stave-text-hero);
    user-select: none;
  }

  .stave-mark {
    display: block;
    flex-shrink: 0;
  }

  .stave-wordmark {
    font-family: var(--stave-font-sans);
    font-size: var(--stave-text-xl);
    font-weight: 700;
    letter-spacing: -0.03em;
    line-height: 1;
    text-transform: lowercase;
  }
</style>
