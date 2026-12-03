import type { LayoutLoad } from './$types';
import { endpoints, getJsonOrNull } from '$lib/api';
import { groupConcepts } from '$lib/concepts';
import type { AnalysisProjectJSON, ConceptInfo } from '$lib/types';

export const ssr = false;
import '@fontsource/noto-sans-mono';
import 'inter-ui/inter-variable.css';
import '../app.css';

export const load: LayoutLoad = async ({ fetch }) => {
  const [classes, project] = await Promise.all([
    getJsonOrNull<{ info: ConceptInfo[] }>(endpoints.conceptClasses, fetch),
    // Without an analysis there is no project yet
    getJsonOrNull<AnalysisProjectJSON>(endpoints.project, fetch)
  ]);
  return { conceptGroups: groupConcepts(classes?.info ?? []), project };
};
