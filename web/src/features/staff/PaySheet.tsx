import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useActionKey } from '@/api/idempotency'
import { pos } from '@/api/pos'
import { Button, ErrorNotice, Field, Sheet } from '@/components/ui'
import { amountText, formatMoney, money, parseAmount } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { Bill } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'
import { outstandingOf, roundSums } from './billMath'
import { TILL } from './stale'

const METHODS = ['CASH', 'CARD', 'VOUCHER'] as const

/** The whole bill or a part of it. Only cash can be more than what is charged, and the rest is change. */
export function PaySheet({ bill, onClose }: { bill: Bill; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const once = useActionKey()
  const currency = bill.total!.currency
  const left = outstandingOf(bill)
  const [method, setMethod] = useState<(typeof METHODS)[number]>('CASH')
  const [amount, setAmount] = useState(() => amountText(money(left, currency)))
  const [tendered, setTendered] = useState('')
  const [reference, setReference] = useState('')

  const cash = method === 'CASH'
  const charged = parseAmount(amount)
  const given = !cash || tendered.trim() === '' ? charged : parseAmount(tendered)
  const valid = charged !== null && charged > 0 && charged <= left && given !== null && given >= charged
  const pay = useAction(
    () =>
      once((key) =>
        pos.pay(
          id,
          bill.id!.value,
          {
            method,
            amount: money(charged ?? 0, currency),
            tendered: cash ? money(given ?? 0, currency) : undefined,
            reference: cash ? '' : reference.trim(),
          },
          key,
        ),
      ),
    { stale: TILL, onDone: onClose },
  )

  return (
    <Sheet title={`${t('till.billNo', { number: bill.billNo })} · ${formatMoney(money(left, currency))}`} onClose={onClose}>
      <form
        className="stack"
        onSubmit={(event) => {
          event.preventDefault()
          if (valid) pay.mutate()
        }}
      >
        <div className="row" role="group" aria-label={t('till.methodLabel')}>
          {METHODS.map((key) => (
            <Button key={key} aria-pressed={method === key} onClick={() => setMethod(key)}>
              {t(`till.method.${key}`)}
            </Button>
          ))}
        </div>
        <Field label={t('till.charge', { currency })} hint={charged !== null && charged > left ? t('till.tooMuch') : t('till.partHint')}>
          <input className="input" inputMode="decimal" required value={amount} onChange={(e) => setAmount(e.target.value)} />
        </Field>
        {cash ? (
          <>
            <Field label={t('till.tendered', { currency })}>
              <input
                className="input"
                inputMode="decimal"
                placeholder={amount}
                value={tendered}
                onChange={(e) => setTendered(e.target.value)}
              />
            </Field>
            <div className="row">
              {roundSums(charged ?? 0, currency).map((sum) => (
                <Button key={sum} small onClick={() => setTendered(amountText(money(sum, currency)))}>
                  {formatMoney(money(sum, currency))}
                </Button>
              ))}
            </div>
            <p className="row row--between flush large">
              <span>{t('till.change')}</span>
              <strong className="num">{formatMoney(money(valid ? given - charged : 0, currency))}</strong>
            </p>
          </>
        ) : (
          <Field label={t('till.reference')} hint={t('till.referenceHint')}>
            <input className="input" maxLength={100} value={reference} onChange={(e) => setReference(e.target.value)} />
          </Field>
        )}
        <ErrorNotice error={pay.error} />
        <Button type="submit" variant="primary" full disabled={pay.isPending || !valid}>
          {t('till.payAmount', { amount: formatMoney(money(charged ?? 0, currency)) })}
        </Button>
      </form>
    </Sheet>
  )
}
