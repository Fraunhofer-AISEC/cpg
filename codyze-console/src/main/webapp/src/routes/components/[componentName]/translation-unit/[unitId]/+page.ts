import { throwError } from '$lib/errors';
import type { NodeJSON, TranslationUnitJSON } from '$lib/types';
import type { PageLoad } from './$types';
import { endpoints } from '$lib/api';

export const load: PageLoad = async ({ fetch, params, parent }) => {
  // Get component data from parent layout
  const { component, conceptGroups } = await parent();

  // General information about the translation unit.
  const translationUnit: TranslationUnitJSON = await fetch(
    endpoints.translationUnit(params.componentName, params.unitId)
  )
    .then(throwError)
    .then((res) => res.json());

  // Out node information
  const astNodes: NodeJSON[] = await fetch(
    endpoints.translationUnitPart(params.componentName, params.unitId, 'ast-nodes')
  )
    .then(throwError)
    .then((res) => res.json());
  const overlayNodes: NodeJSON[] = await fetch(
    endpoints.translationUnitPart(params.componentName, params.unitId, 'overlay-nodes')
  )
    .then(throwError)
    .then((res) => res.json());

  return { translationUnit, astNodes, overlayNodes, conceptGroups, component };
};
