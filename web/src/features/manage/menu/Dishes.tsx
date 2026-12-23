import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { menus } from '@/api/menu'
import { Badge, Button, Confirm, Empty, ErrorNotice, Field, Loaded, NumberInput, Panel, Sheet } from '@/components/ui'
import { formatMoney } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { Menu, MenuItem, MenuSection, MenuSetup } from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'
import { ItemSheet } from './ItemSheet'
import { MENU } from './shared'

type Open =
  | { kind: 'menu'; menu: Menu | null }
  | { kind: 'section'; section: MenuSection | null }
  | { kind: 'item'; section: MenuSection; item: MenuItem | null }

export function Dishes({ setup }: { setup: MenuSetup }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [menuId, setMenuId] = useState(() => (setup.menus.find((menu) => menu.status === 'ACTIVE') ?? setup.menus[0])!.id!.value)
  const [open, setOpen] = useState<Open | null>(null)
  const chosen = setup.menus.find((menu) => menu.id?.value === menuId) ?? setup.menus[0]!
  const menu = useQuery({
    queryKey: ['menu', id, 'admin', menuId],
    queryFn: () => menus.get(id, { menuId, includeUnavailable: true }),
  })

  return (
    <>
      <div className="row row--between">
        <div className="row">
          {setup.menus.length > 1 && (
            <select className="input input--auto" aria-label={t('menu.menuName')} value={menuId} onChange={(e) => setMenuId(e.target.value)}>
              {setup.menus.map((each) => (
                <option key={each.id?.value} value={each.id?.value}>
                  {each.name}
                </option>
              ))}
            </select>
          )}
          <Badge tone={chosen.status === 'ACTIVE' ? 'ok' : 'warn'}>{t(`menu.status.${chosen.status}`)}</Badge>
          <Button small onClick={() => setOpen({ kind: 'menu', menu: chosen })}>
            {t('menu.editMenu')}
          </Button>
          <Button small variant="quiet" onClick={() => setOpen({ kind: 'menu', menu: null })}>
            {t('menu.addMenu')}
          </Button>
        </div>
        <Button variant="primary" onClick={() => setOpen({ kind: 'section', section: null })}>
          {t('menu.addSection')}
        </Button>
      </div>
      <Loaded query={menu}>
        {({ sections }) =>
          sections.length === 0 ? (
            <Empty title={t('menu.noSections')} hint={t('menu.noSectionsHint')} />
          ) : (
            sections.map((section) => (
              <Panel
                key={section.id?.value}
                title={section.name}
                actions={
                  <>
                    <Button small onClick={() => setOpen({ kind: 'section', section })}>
                      {t('app.edit')}
                    </Button>
                    <Button small variant="primary" onClick={() => setOpen({ kind: 'item', section, item: null })}>
                      {t('menu.addItem')}
                    </Button>
                  </>
                }
              >
                {section.items.length === 0 && <p className="dim flush">{t('menu.noItems')}</p>}
                <ul className="list">
                  {section.items.map((item) => (
                    <ItemRow key={item.id?.value} item={item} onEdit={() => setOpen({ kind: 'item', section, item })} />
                  ))}
                </ul>
              </Panel>
            ))
          )
        }
      </Loaded>
      {open?.kind === 'menu' && <MenuSheet menu={open.menu} onClose={() => setOpen(null)} onSaved={setMenuId} />}
      {open?.kind === 'section' && (
        <SectionSheet menuId={menuId} section={open.section} order={menu.data?.sections.length ?? 0} onClose={() => setOpen(null)} />
      )}
      {open?.kind === 'item' && (
        <ItemSheet setup={setup} sections={menu.data?.sections ?? []} section={open.section} item={open.item} onClose={() => setOpen(null)} />
      )}
    </>
  )
}

function ItemRow({ item, onEdit }: { item: MenuItem; onEdit: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const toggle = useAction(() => menus.setAvailable(id, item.id!.value, !item.available), { stale: MENU })
  return (
    <li>
      <div className="row row--between row--top">
        <div className="grow grow--text">
          <strong>{item.name}</strong> {!item.available && <Badge tone="warn">{t('till.soldOut')}</Badge>}
          {item.description && <div className="small dim">{item.description}</div>}
          {item.modifierGroups.length > 0 && <div className="small dim">{item.modifierGroups.map((group) => group.name).join(', ')}</div>}
        </div>
        <div className="row">
          {item.price ? <span className="num">{formatMoney(item.price)}</span> : <Badge tone="alert">{t('till.noPrice')}</Badge>}
          <Button small disabled={toggle.isPending} onClick={() => toggle.mutate()}>
            {t(item.available ? 'menu.markOut' : 'menu.markIn')}
          </Button>
          <Button small onClick={onEdit}>
            {t('app.edit')}
          </Button>
        </div>
      </div>
      <ErrorNotice error={toggle.error} />
    </li>
  )
}

function MenuSheet({ menu, onClose, onSaved }: { menu: Menu | null; onClose: () => void; onSaved: (menuId: string) => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [form, setForm] = useState({ name: menu?.name ?? '', status: menu?.status ?? 'DRAFT' })
  const save = useAction(() => menus.saveMenu(id, { id: menu?.id, name: form.name.trim(), status: form.status }), {
    stale: MENU,
    onDone: (saved) => {
      onSaved(saved.id!.value)
      onClose()
    },
  })
  return (
    <Sheet title={t(menu ? 'menu.editMenu' : 'menu.addMenu')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('menu.menuName')}>
          <input className="input" required maxLength={80} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
        </Field>
        <Field label={t('bookings.status')} hint={t('menu.statusHint')}>
          <select className="input" value={form.status} onChange={(e) => setForm({ ...form, status: e.target.value })}>
            {['DRAFT', 'ACTIVE', 'ARCHIVED'].map((status) => (
              <option key={status} value={status}>
                {t(`menu.status.${status}`)}
              </option>
            ))}
          </select>
        </Field>
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={save.isPending}>
            {t('app.save')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}

function SectionSheet({ menuId, section, order, onClose }: { menuId: string; section: MenuSection | null; order: number; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [form, setForm] = useState({ name: section?.name ?? '', displayOrder: section?.displayOrder ?? order })
  const [retiring, setRetiring] = useState(false)
  const save = useAction(() => menus.saveSection(id, menuId, { ...form, name: form.name.trim(), id: section?.id }), { stale: MENU, onDone: onClose })
  const retire = useAction(() => menus.retireSection(id, section!.id!.value), { stale: MENU, onDone: onClose })
  return (
    <Sheet title={t(section ? 'menu.editSection' : 'menu.addSection')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('menu.sectionName')}>
          <input className="input" required maxLength={80} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
        </Field>
        <Field label={t('plan.order')} hint={t('plan.orderHint')}>
          <NumberInput value={form.displayOrder} onChange={(value) => setForm({ ...form, displayOrder: value })} />
        </Field>
        <ErrorNotice error={save.error} />
        <div className="row row--between">
          {section ? (
            <Button variant="danger" onClick={() => setRetiring(true)}>
              {t('menu.retireSection')}
            </Button>
          ) : (
            <span />
          )}
          <div className="row">
            <Button onClick={onClose}>{t('app.cancel')}</Button>
            <Button type="submit" variant="primary" disabled={save.isPending}>
              {t('app.save')}
            </Button>
          </div>
        </div>
      </form>
      {retiring && section && (
        <Confirm
          title={`${t('menu.retireSection')}: ${section.name}`}
          confirm={t('menu.retireSection')}
          busy={retire.isPending}
          error={retire.error}
          onConfirm={() => retire.mutate()}
          onClose={() => setRetiring(false)}
        >
          <p className="flush">{t('menu.retireSectionHint', { count: section.items.length })}</p>
        </Confirm>
      )}
    </Sheet>
  )
}
