import { useTranslation } from 'react-i18next'
import { ButtonLink, Page } from '@/components/ui'

export default function NotFound() {
  const { t } = useTranslation()
  return (
    <Page width="narrow" title={t('notFound.title')} subtitle={t('notFound.hint')}>
      <div>
        <ButtonLink to="/" variant="primary">
          {t('notFound.home')}
        </ButtonLink>
      </div>
    </Page>
  )
}
