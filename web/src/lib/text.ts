/** For searching: `Čačak` and `cacak` are the same thing typed on different keyboards. */
export const fold = (text: string): string =>
  text
    .toLowerCase()
    .replaceAll('đ', 'd')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
