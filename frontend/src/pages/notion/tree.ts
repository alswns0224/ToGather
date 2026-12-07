import type { NotionPageResponse } from './api';

export interface TreeRow {
  page: NotionPageResponse;
  depth: number;
  hasChildren: boolean;
}

/** Notion ID는 하이픈이 있을 때도 없을 때도 있어 비교 전에 맞춘다. */
export const normalizeId = (id: string) => id.replace(/-/g, '').toLowerCase();

/**
 * 문서 목록을 Notion처럼 부모 → 하위 순서로 펼친다. 부모가 목록에 없으면 최상위로 둔다.
 * 같은 부모 안에서는 받은 순서(최근 수정순)를 유지한다. collapsed에 든 문서의 하위는 건너뛴다.
 */
export function flattenTree(pages: NotionPageResponse[], collapsed: Set<number> = new Set()): TreeRow[] {
  const ids = new Set(pages.map((p) => normalizeId(p.pageId)));
  const children = new Map<string, NotionPageResponse[]>();
  for (const p of pages) {
    const parent = p.parentPageId && ids.has(normalizeId(p.parentPageId)) ? normalizeId(p.parentPageId) : '';
    if (parent === normalizeId(p.pageId)) continue;
    children.set(parent, [...(children.get(parent) ?? []), p]);
  }
  const rows: TreeRow[] = [];
  const seen = new Set<number>();
  // 접힌 문서의 하위도 끝까지 훑되(아래에서 최상위로 다시 넣지 않도록) 화면에는 넣지 않는다.
  const walk = (parent: string, depth: number, visible: boolean) => {
    for (const page of children.get(parent) ?? []) {
      if (seen.has(page.contentRefId)) continue;
      seen.add(page.contentRefId);
      const key = normalizeId(page.pageId);
      const hasChildren = (children.get(key)?.length ?? 0) > 0;
      if (visible) rows.push({ page, depth, hasChildren });
      walk(key, depth + 1, visible && !collapsed.has(page.contentRefId));
    }
  };
  walk('', 0, true);
  // 부모끼리 서로를 가리키는 등 최상위에서 닿지 않는 문서도 빠뜨리지 않는다.
  for (const page of pages) {
    if (!seen.has(page.contentRefId)) rows.push({ page, depth: 0, hasChildren: false });
  }
  return rows;
}

/** 이 문서 아래에 하위 페이지를 만들 수 있는지 (페이지를 연동 대상으로 고른 경우만) */
export const canHaveChildren = (page: NotionPageResponse) =>
  !page.isOriginDeleted && page.databaseId.startsWith('page:');
