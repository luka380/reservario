import { useEffect } from 'react'
import { useLocation } from 'react-router-dom'

const STORAGE_KEY = 'reservario.theme'

/**
 * Dark for the staff and management areas, light for the guest site.
 *
 * Decided by where you are rather than by the operating system, because the need is about
 * the room and not the device: a bright screen in a restaurant at nine in the evening is a
 * light source pointed at the guests, and the same tablet is fine at eleven in the morning
 * on the guest site.
 *
 * A person can override it, and that choice sticks — the one thing worse than the wrong
 * default is a wrong default you cannot change.
 */
export function useTheme() {
  const { pathname } = useLocation()

  useEffect(() => {
    const chosen = readChoice()
    const staffArea = pathname.startsWith('/sala') || pathname.startsWith('/uprava')
    const dark = chosen ?? staffArea
    document.documentElement.classList.toggle('dark', dark)
  }, [pathname])
}

export function readChoice(): boolean | null {
  try {
    const stored = localStorage.getItem(STORAGE_KEY)
    return stored === null ? null : stored === 'dark'
  } catch {
    // Private browsing, or storage disabled. The default by area is a fine answer.
    return null
  }
}

export function chooseTheme(dark: boolean) {
  try {
    localStorage.setItem(STORAGE_KEY, dark ? 'dark' : 'light')
  } catch {
    // Nothing to do; the class below still applies for this tab.
  }
  document.documentElement.classList.toggle('dark', dark)
}

export function clearChoice() {
  try {
    localStorage.removeItem(STORAGE_KEY)
  } catch {
    // As above.
  }
}
