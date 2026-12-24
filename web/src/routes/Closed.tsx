import { Link } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useHere } from './here'

/** Says that the restaurant has closed for good, and where everything from before still is. */
export function Closed() {
  const { t } = useTranslation()
  const { slug, can } = useHere()
  const kept = (
    [
      ['timeline:read', `/uprava/${slug}/istorija`, 'pages.history'],
      ['receipt:issue', `/sala/${slug}/racuni`, 'pages.receipts'],
      ['reservation:read', `/sala/${slug}/rezervacije`, 'pages.bookings'],
    ] as const
  ).filter(([permission]) => can(permission))
  return (
    <div role="status" className="notice stack">
      <strong>{t('settings.statusHint.RETIRED')}</strong>
      <p className="flush">{t('overview.closed')}</p>
      <div className="row">
        {kept.map(([, to, title]) => (
          <Link key={to} to={to}>
            {t(title)}
          </Link>
        ))}
      </div>
    </div>
  )
}
