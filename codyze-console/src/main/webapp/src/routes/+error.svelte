<script lang="ts">
  import { page } from '$app/state';
</script>

<div class="container mx-auto p-4">
  <div class="rounded bg-bad-soft p-3 text-bad">
    {page.error?.message}
  </div>
  <div class="mt-4">
    <a href="/" class="text-brand hover:underline">Back to Dashboard</a>
  </div>
</div>
