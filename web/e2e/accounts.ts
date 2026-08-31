/** The accounts `deploy/seed/seed.mjs` creates. */
export const ACCOUNTS = {
  owner: { email: 'vlasnik@reservario.rs', password: 'Vlasnik-lozinka-2026' },
  manager: { email: 'menadzer@reservario.rs', password: 'Menadzer-lozinka-2026' },
  host: { email: 'domacin@reservario.rs', password: 'Domacin-lozinka-2026' },
  server: { email: 'konobar@reservario.rs', password: 'Konobar-lozinka-2026' },
  guest: { email: 'gost@example.com', password: 'Gost-lozinka-2026' },
} as const

export const SLUG = 'tri-sesira'
