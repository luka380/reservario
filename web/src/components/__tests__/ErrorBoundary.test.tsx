import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Link, MemoryRouter, Route, Routes } from 'react-router-dom'
import { afterEach, expect, it, vi } from 'vitest'
import { ErrorBoundary } from '../ErrorBoundary'

const Broken = () => {
  throw new Error('a bug')
}

afterEach(() => vi.restoreAllMocks())

it('keeps the rest of the page when one screen breaks, and recovers on the next one', async () => {
  vi.spyOn(console, 'error').mockImplementation(() => undefined)
  render(
    <MemoryRouter>
      <Link to="/fine">elsewhere</Link>
      <ErrorBoundary>
        <Routes>
          <Route path="/" element={<Broken />} />
          <Route path="/fine" element={<p>all well</p>} />
        </Routes>
      </ErrorBoundary>
    </MemoryRouter>,
  )
  expect(screen.getByRole('alert')).toHaveTextContent('Nešto se pokvarilo')

  await userEvent.click(screen.getByRole('link', { name: 'elsewhere' }))

  expect(screen.getByText('all well')).toBeVisible()
})
