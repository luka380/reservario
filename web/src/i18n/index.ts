import i18n from 'i18next'
import { initReactI18next } from 'react-i18next'
import sr from './sr.json'
import en from './en.json'

/**
 * Serbian is the product; English is the fallback.
 *
 * Keys, code and comments stay in English so the codebase reads to anyone, while every
 * string a person sees comes out of these two files. The test beside them asserts the key
 * sets are identical, so a screen cannot quietly ship half-translated.
 */
void i18n.use(initReactI18next).init({
  resources: { sr: { translation: sr }, en: { translation: en } },
  lng: 'sr',
  fallbackLng: 'en',
  interpolation: { escapeValue: false },
  returnNull: false,
})

export default i18n
