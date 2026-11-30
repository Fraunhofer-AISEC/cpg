import type { PageLoad } from './$types';
import type { AnalysisResultJSON } from '$lib/types';
import { endpoints } from '$lib/api';

export const load: PageLoad = async ({ fetch }) => {
  try {
    const response = await fetch(endpoints.result);

    if (response.ok) {
      const result: AnalysisResultJSON = await response.json();
      return { result };
    }

    return { result: null };
  } catch (error) {
    console.error('Error loading requirements data:', error);
    return { result: null };
  }
};
