import { useEffect, useSyncExternalStore } from 'react'
import { useLocation } from 'react-router-dom'

const STORAGE_KEY = 'reservario.theme'
const listeners = new Set<() => void>()
let choice = readChoice()

function readChoice(): boolean | null {
  try {
    const stored = localStorage.getItem(STORAGE_KEY)
    return stored === null ? null : stored === 'dark'
  } catch {
    return null
  }
}

export function chooseTheme(dark: boolean) {
  choice = dark
  try {
    localStorage.setItem(STORAGE_KEY, dark ? 'dark' : 'light')
  } catch {
    // The choice then lasts as long as the page.
  }
  listeners.forEach((listener) => listener())
}

function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => listeners.delete(listener)
}

/**
 * Dark on the floor, light elsewhere, until the person chooses for themselves. The room
 * decides rather than the device: a bright tablet in a dim restaurant shines at the guests.
 */
export function useTheme(): boolean {
  const { pathname } = useLocation()
  const chosen = useSyncExternalStore(subscribe, () => choice)
  const dark = chosen ?? pathname.startsWith('/sala')

  useEffect(() => {
    document.documentElement.classList.toggle('dark', dark)
  }, [dark])
  return dark
}
