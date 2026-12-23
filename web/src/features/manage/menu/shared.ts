import type { PriceList } from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'

/** What changing the menu or a price makes out of date. */
export const MENU = ['menu', 'menu-setup', 'prices']

/** The stations an order is sent to. */
export const STATIONS = ['KITCHEN', 'BAR', 'DESSERT']

/** The everyday list, which the others only override now and then. */
export const regularList = (lists: PriceList[]) =>
  lists.filter((list) => list.status === 'ACTIVE').sort((a, b) => a.priority - b.priority)[0]
