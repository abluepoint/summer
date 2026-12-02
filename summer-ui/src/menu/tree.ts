export type MenuNode<T> = T & { children?: MenuNode<T>[] };

/** Return new nodes so expanding the tree never changes the publication payload. */
export function menuTree<T extends { menuId: string; parentMenuId?: string }>(
  items: T[]
): MenuNode<T>[] {
  const nodes = new Map(
    items.map((item) => [item.menuId, { ...item } as MenuNode<T>])
  );
  const roots: MenuNode<T>[] = [];
  nodes.forEach((node) => {
    const parent = nodes.get(node.parentMenuId);
    if (parent) (parent.children ||= []).push(node);
    else roots.push(node);
  });
  return roots;
}
