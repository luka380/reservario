import i18n from 'i18next'
import { initReactI18next } from 'react-i18next'
import sr from './sr.json'
import en from './en.json'

export type Language = 'sr' | 'en'

const STORAGE_KEY = 'reservario.language'

function stored(): Language {
  try {
    return localStorage.getItem(STORAGE_KEY) === 'en' ? 'en' : 'sr'
  } catch {
    return 'sr'
  }
}

void i18n.use(initReactI18next).init({
  resources: { sr: { translation: sr }, en: { translation: en } },
  lng: stored(),
  supportedLngs: ['sr', 'en'],
  fallbackLng: 'sr',
  interpolation: { escapeValue: false },
  returnNull: false,
})
document.documentElement.lang = i18n.language

export const language = (): Language => (i18n.language === 'en' ? 'en' : 'sr')

export function chooseLanguage(next: Language) {
  try {
    localStorage.setItem(STORAGE_KEY, next)
  } catch {
    // Storage may be off. The choice then lasts as long as the page.
  }
  document.documentElement.lang = next
  void i18n.changeLanguage(next)
}

export default i18n
