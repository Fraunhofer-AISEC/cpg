<script lang="ts">
  interface Props {
    message?: string;
    size?: 'sm' | 'md' | 'lg';
  }

  let { message = 'Loading...', size = 'md' }: Props = $props();

  const sizeClasses = {
    sm: 'h-6 w-6',
    md: 'h-8 w-8',
    lg: 'h-12 w-12'
  };
</script>

<div class="flex items-center justify-center py-12">
  <div
    class="{sizeClasses[size]} animate-spin rounded-full border-2 border-line-strong border-t-brand"
  ></div>
  <p class="ml-2 text-ink-soft">{message}</p>
</div>
