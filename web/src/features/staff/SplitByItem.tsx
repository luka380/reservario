import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { pos } from '@/api/pos'
import { uuid } from '@/api/request'
import { Button, ErrorNotice, Stepper } from '@/components/ui'
import { formatMoney, formatQuantity } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { Bill } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'
import type { OrderLine } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { TILL } from './stale'

/** One thing to be put on a bill: a single plate, or a line that cannot be counted out, like half a kilo. */
interface Portion {
  key: string
  line: OrderLine
  quantity: string
  billNo: number
}

/** Two coffees on one line are two things to share out between two people. */
export function portionsOf(lines: OrderLine[], bills: Bill[]): Portion[] {
  return lines.flatMap((line) => {
    const lineId = line.id!.value
    const count = Number(line.quantity)
    const whole = Number.isInteger(count) && count <= 50
    const holding = bills.find((bill) => bill.lines.some((share) => share.orderLineId?.value === lineId))
    const billNo = bills.length > 1 ? (holding?.billNo ?? 1) : 1
    if (!whole) return [{ key: lineId, line, quantity: line.quantity, billNo }]
    return Array.from({ length: count }, (_, index) => ({ key: `${lineId}/${index}`, line, quantity: '1', billNo }))
  })
}

export function SplitByItem({ sessionId, lines, bills, onClose }: { sessionId: string; lines: OrderLine[]; bills: Bill[]; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [count, setCount] = useState(Math.max(2, bills.length))
  const [portions, setPortions] = useState(() => portionsOf(lines, bills))
  const numbers = Array.from({ length: count }, (_, index) => index + 1)
  const used = new Set(portions.map((portion) => portion.billNo))

  const split = useAction(
    () =>
      pos.split(id, sessionId, {
        mode: 'BY_ITEM',
        assignments: portions.map((portion) => ({
          billNo: portion.billNo,
          orderLineId: uuid(portion.line.id!.value),
          quantityShare: portion.quantity,
        })),
      }),
    { stale: TILL, onDone: onClose },
  )

  return (
    <>
      <div className="row row--between">
        <span>{t('till.howManyBills')}</span>
        <Stepper
          label={t('till.howManyBills')}
          value={count}
          min={2}
          max={12}
          onChange={(next) => {
            setCount(next)
            setPortions(portions.map((portion) => ({ ...portion, billNo: Math.min(portion.billNo, next) })))
          }}
        />
      </div>
      <ul className="list list--tight">
        {portions.map((portion) => (
          <li key={portion.key} className="row row--between" role="group" aria-label={portion.line.itemName}>
            <span className="grow">
              {portion.quantity !== '1' && `${formatQuantity(portion.quantity)}× `}
              {portion.line.itemName} <span className="dim small num">{formatMoney(portion.line.unitPrice)}</span>
            </span>
            <span className="row">
              {numbers.map((billNo) => (
                <Button
                  key={billNo}
                  small
                  aria-label={t('till.billNo', { number: billNo })}
                  aria-pressed={portion.billNo === billNo}
                  onClick={() => setPortions(portions.map((other) => (other === portion ? { ...portion, billNo } : other)))}
                >
                  {billNo}
                </Button>
              ))}
            </span>
          </li>
        ))}
      </ul>
      <ErrorNotice error={split.error} />
      <div className="row row--end">
        <Button onClick={onClose}>{t('app.cancel')}</Button>
        <Button variant="primary" disabled={split.isPending} disabledReason={used.size < 2 && t('till.oneBillOnly')} onClick={() => split.mutate()}>
          {t('till.split')}
        </Button>
      </div>
    </>
  )
}
