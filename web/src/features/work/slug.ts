/** `Kod tri šešira` becomes `kod-tri-sesira`, an address somebody can type on any keyboard. */
export function slugOf(name: string): string {
  return name
    .toLowerCase()
    .replaceAll('đ', 'dj')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[^a-z0-9]+/g, '-')
    .slice(0, 60)
    .replace(/^-+|-+$/g, '')
}
