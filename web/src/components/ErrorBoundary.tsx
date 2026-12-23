import { Component, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { useLocation } from 'react-router-dom'
import { Button, Empty, Page } from './ui'

class Boundary extends Component<{ path: string; fallback: ReactNode; children: ReactNode }, { broken: boolean }> {
  override state = { broken: false }

  static getDerivedStateFromError() {
    return { broken: true }
  }

  override componentDidUpdate(before: { path: string }) {
    if (this.state.broken && before.path !== this.props.path) this.setState({ broken: false })
  }

  override render() {
    return this.state.broken ? this.props.fallback : this.props.children
  }
}

/**
 * Keeps one broken screen from taking the navigation with it. A screen whose code was replaced
 * by a newer release while the tab was open ends up here too, and loading again fixes that.
 */
export function ErrorBoundary({ children }: { children: ReactNode }) {
  const { t } = useTranslation()
  const { pathname } = useLocation()
  const fallback = (
    <Page>
      <div role="alert">
        <Empty title={t('app.broken')} hint={t('app.brokenHint')}>
          <Button variant="primary" onClick={() => window.location.reload()}>
            {t('app.reload')}
          </Button>
        </Empty>
      </div>
    </Page>
  )
  return (
    <Boundary path={pathname} fallback={fallback}>
      {children}
    </Boundary>
  )
}
