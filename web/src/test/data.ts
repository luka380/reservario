/** Answers as the gateway sends them, for the screens under test. */
export const RESTAURANT = {
  id: { value: 'r1' },
  slug: 'tri-sesira',
  name: 'Tri šešira',
  timezone: 'Europe/Belgrade',
  currency: 'RSD',
  status: 'ACTIVE',
  phone: '021 555 123',
  minPartySize: 1,
  maxPartySize: 8,
  bookingHorizonDays: 60,
}

export const rsd = (amount: number) => ({ amountMinor: String(Math.round(amount * 100)), currency: 'RSD' })

export const problem = (status: number, title: string, detail = '', more: object = {}) => ({ status, title, detail, ...more })

/** `n` hours from now, as an instant on the wire. */
export const hoursFromNow = (n: number) => new Date(Date.now() + n * 3_600_000).toISOString()
