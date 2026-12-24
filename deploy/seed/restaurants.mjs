/** The two restaurants of the demo, as data. */

import { TIMEZONE } from './lib.mjs'

const table = (label, seats, x, y, shape = 'SQUARE') => {
  const [min, max] = seats
  const width = shape === 'RECTANGLE' ? 150 : shape === 'BAR' ? 60 : 90
  return { label, seatsMin: min, seatsMax: max, posX: x, posY: y, width, height: shape === 'BAR' ? 60 : 90, shape, divisible: shape === 'RECTANGLE' }
}

export const KAFANA = {
  taxNumber: '100000001',
  serviceChargePercent: '10',
  details: {
    slug: 'tri-sesira',
    name: 'Tri šešira',
    description: 'Kafana na Skadarliji: roštilj, domaće vino i muzika uveče.',
    timezone: TIMEZONE,
    currency: 'RSD',
    phone: '+381 11 000 0001',
    email: 'rezervacije@trisesira.example',
    addressLine: 'Skadarska 100',
    city: 'Beograd',
    bookingHorizonDays: 60,
    minPartySize: 1,
    maxPartySize: 12,
  },
  areas: [
    {
      name: 'Glavna sala',
      indoor: true,
      smoking: false,
      tables: [
        table('S1', [1, 2], 20, 20, 'ROUND'),
        table('S2', [2, 4], 140, 20),
        table('S3', [2, 4], 260, 20),
        table('S4', [2, 4], 380, 20),
        table('S5', [4, 6], 20, 150, 'RECTANGLE'),
        table('S6', [4, 6], 200, 150, 'RECTANGLE'),
        table('S7', [1, 2], 380, 150, 'ROUND'),
        table('S8', [6, 12], 20, 280, 'RECTANGLE'),
        table('S9', [2, 4], 200, 280),
        table('S10', [2, 4], 320, 280),
      ],
    },
    {
      name: 'Bašta',
      indoor: false,
      smoking: true,
      tables: [
        table('B1', [2, 4], 520, 20),
        table('B2', [2, 4], 640, 20),
        table('B3', [2, 4], 760, 20),
        table('B4', [4, 8], 520, 150, 'RECTANGLE'),
        table('B5', [1, 2], 700, 150, 'ROUND'),
        table('B6', [1, 2], 820, 150, 'ROUND'),
        table('B7', [4, 8], 520, 280, 'RECTANGLE'),
        table('B8', [2, 4], 700, 280),
      ],
    },
    {
      name: 'Šank',
      indoor: true,
      smoking: false,
      tables: [
        table('K1', [1, 2], 20, 410, 'BAR'),
        table('K2', [1, 2], 110, 410, 'BAR'),
        table('K3', [1, 2], 200, 410, 'BAR'),
        table('K4', [1, 2], 290, 410, 'BAR'),
      ],
    },
  ],
  combinations: [
    { label: 'S2+S3', tables: ['S2', 'S3'], seatsMin: 5, seatsMax: 8 },
    { label: 'B1+B2+B3', tables: ['B1', 'B2', 'B3'], seatsMin: 9, seatsMax: 12 },
  ],
  sections: [
    { name: 'Unutra levo', color: '#7a4522', tables: ['S1', 'S2', 'S5', 'S8'] },
    { name: 'Unutra desno', color: '#2f6b3f', tables: ['S3', 'S4', 'S6', 'S7', 'S9', 'S10'] },
  ],
  turnTimes: [
    { minParty: 1, maxParty: 2, minutes: 90 },
    { minParty: 3, maxParty: 4, minutes: 120 },
    { minParty: 5, maxParty: 12, minutes: 150 },
  ],
  // Fixed sittings on weekdays, any quarter of an hour at the weekend, one sitting on New Year's Eve.
  rules: [
    { recurrence: 'WEEKLY', weekdayMask: 0b0011111, windows: [lunch('FIXED', 30), dinner('FIXED', 30, '23:30')] },
    { recurrence: 'WEEKLY', weekdayMask: 0b1100000, windows: [lunch('FLEXIBLE', 15), dinner('FLEXIBLE', 15, '01:00')] },
    {
      recurrence: 'DATE',
      newYearsEve: true,
      note: 'Doček Nove godine, jedan termin u 20:00',
      windows: [
        { name: 'Doček', opensAt: '20:00', closesAt: '03:00', crossesMidnight: true, slotMode: 'FIXED', slotIntervalMinutes: 240, lastSeatingMinutesBeforeClose: 360, displayOrder: 1 },
      ],
    },
  ],
  menu: {
    name: 'Stalni jelovnik',
    taxRates: [
      { name: 'Opšta stopa', percent: '20', isDefault: true },
      { name: 'Posebna stopa', percent: '10', isDefault: false },
    ],
    modifiers: [
      { name: 'Pečenje', minSelect: 1, maxSelect: 1, options: [['Slabije pečeno', 0], ['Srednje pečeno', 0], ['Dobro pečeno', 0]] },
      { name: 'Dodaci', minSelect: 0, maxSelect: 3, options: [['Kajmak', 150], ['Ajvar', 120], ['Luk', 0]] },
    ],
    // name, description, price, happy hour price, modifiers, allergens
    sections: [
      ['Predjela', 'KITCHEN', [
        ['Kajmak', 'Domaći, sa Zlatibora', 480, null, [], ['mleko']],
        ['Ajvar', 'Pečen na šporetu na drva', 420],
        ['Pršuta', 'Zlatiborska goveđa, 100 g', 890],
        ['Teleća čorba', '', 520],
      ]],
      ['Roštilj', 'KITCHEN', [
        ['Ćevapi', 'Deset komada, somun i luk', 980, null, ['Dodaci'], ['gluten']],
        ['Pljeskavica', 'Punjena kajmakom', 1120, null, ['Pečenje', 'Dodaci'], ['mleko']],
        ['Ražnjići', 'Svinjski, uz pomfrit', 1040, null, ['Pečenje']],
        ['Karađorđeva šnicla', 'Uz tartar sos', 1380, null, [], ['gluten', 'jaja', 'mleko']],
      ]],
      ['Prilozi', 'KITCHEN', [
        ['Pomfrit', '', 320],
        ['Srpska salata', 'Paradajz, krastavac, luk', 380],
        ['Šopska salata', 'Sa sirom', 440, null, [], ['mleko']],
      ]],
      ['Deserti', 'KITCHEN', [
        ['Palačinke sa orasima', '', 460, null, [], ['gluten', 'jaja', 'mleko', 'orašasti plodovi']],
        ['Tufahije', 'Jabuke punjene orasima', 440, null, [], ['orašasti plodovi']],
      ]],
      ['Piće', 'BAR', [
        ['Rakija šljivovica', '0,03 l', 280, 220],
        ['Domaće vino', 'Crno, 0,187 l', 420, 340],
        ['Točeno pivo', '0,5 l', 360, 280],
        ['Mineralna voda', '0,33 l', 180],
        ['Domaća kafa', '', 160],
      ]],
    ],
    happyHour: { name: 'Popodnevne cene', priority: 20, weekdayMask: 0b0011111, startsAt: '15:00', endsAt: '18:00' },
  },
}

export const BISTRO = {
  taxNumber: '100000002',
  details: {
    slug: 'bistro-lipa',
    name: 'Bistro Lipa',
    description: 'Mali bistro sa kratkim jelovnikom koji prati sezonu.',
    timezone: TIMEZONE,
    currency: 'RSD',
    phone: '+381 21 000 0002',
    email: 'zdravo@bistrolipa.example',
    addressLine: 'Dunavska 200',
    city: 'Novi Sad',
    bookingHorizonDays: 30,
    minPartySize: 1,
    maxPartySize: 6,
  },
  areas: [
    {
      name: 'Sala',
      indoor: true,
      smoking: false,
      tables: [
        table('1', [1, 2], 20, 20, 'ROUND'),
        table('2', [1, 2], 140, 20, 'ROUND'),
        table('3', [2, 4], 260, 20),
        table('4', [2, 4], 20, 150),
        table('5', [4, 6], 140, 150, 'RECTANGLE'),
        table('6', [2, 4], 320, 150),
      ],
    },
  ],
  combinations: [],
  sections: [],
  turnTimes: [
    { minParty: 1, maxParty: 4, minutes: 90 },
    { minParty: 5, maxParty: 6, minutes: 120 },
  ],
  rules: [
    { recurrence: 'WEEKLY', weekdayMask: 0b1111111, windows: [{ name: 'Ceo dan', opensAt: '09:00', closesAt: '22:00', slotMode: 'FLEXIBLE', slotIntervalMinutes: 30, lastSeatingMinutesBeforeClose: 60, displayOrder: 1 }] },
  ],
  menu: {
    name: 'Jelovnik',
    taxRates: [{ name: 'Opšta stopa', percent: '20', isDefault: true }],
    modifiers: [],
    sections: [
      ['Doručak', 'KITCHEN', [
        ['Kajgana sa sirom', 'Tri jaja, mladi sir', 460, null, [], ['jaja', 'mleko']],
        ['Granola', 'Sa jogurtom i medom', 420, null, [], ['mleko', 'orašasti plodovi']],
      ]],
      ['Glavna jela', 'KITCHEN', [
        ['Rižoto sa vrganjima', '', 940, null, [], ['mleko']],
        ['Pastrmka', 'Uz krompir salatu', 1280, null, [], ['riba']],
      ]],
      ['Piće', 'BAR', [
        ['Limunada', '0,3 l', 290],
        ['Espreso', '', 170],
      ]],
    ],
  },
}

function lunch(slotMode, slotIntervalMinutes) {
  return { name: 'Ručak', opensAt: '12:00', closesAt: '16:00', slotMode, slotIntervalMinutes, lastSeatingMinutesBeforeClose: 60, displayOrder: 1 }
}

function dinner(slotMode, slotIntervalMinutes, closesAt) {
  return {
    name: 'Večera',
    opensAt: '18:00',
    closesAt,
    crossesMidnight: closesAt < '18:00',
    slotMode,
    slotIntervalMinutes,
    lastSeatingMinutesBeforeClose: 90,
    maxCoversPerInterval: 30,
    displayOrder: 2,
  }
}

export const GUESTS = [
  'Milica Đorđević', 'Stefan Popović', 'Ivana Stojanović', 'Nemanja Kostić', 'Aleksandar Tomić', 'Katarina Vuković',
  'Miloš Radovanović', 'Tijana Babić', 'Filip Janković', 'Sara Milošević', 'Đorđe Pavlović', 'Anđela Savić',
  'Dragan Simić', 'Vesna Lukić', 'Bojan Ristić', 'Jovana Mitrović', 'Uroš Lazić', 'Maja Obradović',
  'Vladimir Ćirić', 'Teodora Živković',
]
export const REQUESTS = ['', '', '', 'Sto pored prozora, ako može', '', 'Dolazimo sa bebom', '', 'Alergija na orašaste plodove']
