import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation } from '@tanstack/react-query'
import { booking } from '@/api/booking'
import { Button, ErrorNotice, Field, Page, Panel } from '@/components/ui'
import { keepProof } from './pending'

/** The way back to a booking for somebody who made it without an account. */
export default function FindBooking() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const [code, setCode] = useState('')
  return (
    <Page width="narrow" title={t('findBooking.title')}>
      <Panel>
        <ProofForm
          code={code}
          onFound={(foundCode) => void navigate(`/rezervacija/${foundCode}`)}
          before={
            <Field label={t('booking.code')} hint={t('findBooking.codeHint')}>
              <input className="input" required value={code} onChange={(e) => setCode(e.target.value)} autoCapitalize="characters" />
            </Field>
          }
        />
      </Panel>
    </Page>
  )
}

/** A code can be read over somebody's shoulder, so it takes something else about the booking too. */
export function ProofForm({ code, before, onFound }: { code: string; before?: React.ReactNode; onFound: (code: string) => void }) {
  const { t } = useTranslation()
  const [contact, setContact] = useState('')
  const lookup = useMutation({
    mutationFn: () => booking.lookup(code.trim(), contact.trim()),
    onSuccess: (reservation) => {
      keepProof(reservation.code, contact.trim())
      onFound(reservation.code)
    },
  })
  return (
    <form
      onSubmit={(event) => {
        event.preventDefault()
        lookup.mutate()
      }}
    >
      {before}
      <Field label={t('findBooking.contact')} hint={t('findBooking.contactHint')}>
        <input className="input" required value={contact} onChange={(e) => setContact(e.target.value)} />
      </Field>
      <ErrorNotice error={lookup.error} />
      <Button type="submit" variant="primary" full disabled={lookup.isPending}>
        {t('findBooking.submit')}
      </Button>
    </form>
  )
}
