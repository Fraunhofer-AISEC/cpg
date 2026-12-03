<script lang="ts">
  export type ConfidenceType = 'UndecidedResult' | 'RejectedResult' | 'AcceptedResult';

  interface Props {
    confidence: ConfidenceType;
    size?: 'sm' | 'md';
  }

  let { confidence, size = 'sm' }: Props = $props();

  const confidenceConfig = {
    UndecidedResult: {
      label: 'UndecidedResult',
      bgColor: 'bg-warn-soft',
      textColor: 'text-warn',
      borderColor: 'border-warn-line'
    },
    RejectedResult: {
      label: 'RejectedResult',
      bgColor: 'bg-bad-soft',
      textColor: 'text-bad-strong',
      borderColor: 'border-bad-line'
    },
    AcceptedResult: {
      label: 'AcceptedResult',
      bgColor: 'bg-ok-soft',
      textColor: 'text-ok',
      borderColor: 'border-ok-line'
    }
  };

  const config = $derived(confidenceConfig[confidence]);
  const sizeClasses = $derived(size === 'sm' ? 'px-2 py-0.5 text-xs' : 'px-3 py-1 text-sm');
</script>

<span
  class="inline-flex items-center rounded-full border font-medium {config.bgColor} {config.textColor} {config.borderColor} {sizeClasses}"
>
  {config.label}
</span>
