import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { uuid } from '@/api/request'
import { staff } from '@/api/staff'
import { useSession } from '@/auth/session'
import { Badge, Button, Check, Confirm, Empty, ErrorNotice, Field, Loaded, Panel, Sheet } from '@/components/ui'
import { useAction, useHere } from '@/routes/here'
import type { StaffMember } from '@/api/gen/reservario/restaurant/v1/staff_service_pb.js'

export const POSITIONS = ['SERVER', 'HOST', 'BARTENDER', 'CHEF', 'MANAGER']
const ROLES = ['OWNER', 'MANAGER', 'HOST', 'SERVER', 'BARTENDER']
const STALE = ['staff', 'users', 'roster', 'timeline']

export function People() {
  const { t } = useTranslation()
  const { id, can } = useHere()
  const [former, setFormer] = useState(false)
  const [adding, setAdding] = useState(false)
  const people = useQuery({ queryKey: ['staff', id, former], queryFn: () => staff.list(id, former) })
  const mayManage = can('staff:manage')
  const mayGiveRoles = can('user:manage')
  const users = useQuery({ queryKey: ['users', id], enabled: mayGiveRoles, queryFn: () => staff.users(id) })
  const rolesOf = (userId: string | undefined) =>
    users.data?.users
      .find((user) => user.id?.value === userId)
      ?.scopes.filter((scope) => scope.restaurantId?.value === id)
      .flatMap((scope) => scope.roles) ?? []

  return (
    <Panel
      title={t('staff.people')}
      actions={
        <Button variant="primary" disabledReason={!mayManage && t('errors.PERMISSION_DENIED')} onClick={() => setAdding(true)}>
          {t('staff.add')}
        </Button>
      }
    >
      <p className="dim">{t(mayGiveRoles ? 'staff.rolesHint' : 'staff.ownerGivesRoles')}</p>
      <Check label={t('staff.showFormer')} checked={former} onChange={setFormer} />
      <ErrorNotice error={users.error} />
      <Loaded query={people}>
        {({ staff: members }) =>
          members.length === 0 ? (
            <Empty title={t('staff.none')} hint={t('staff.noneHint')} />
          ) : (
            <ul className="list">
              {members.map((member) => (
                <Member
                  key={member.id?.value}
                  member={member}
                  roles={mayGiveRoles && users.data ? rolesOf(member.userId?.value) : undefined}
                  mayManage={mayManage}
                />
              ))}
            </ul>
          )
        }
      </Loaded>
      {adding && <AddSheet onClose={() => setAdding(false)} />}
    </Panel>
  )
}

function Member({ member, roles, mayManage }: { member: StaffMember; roles?: string[]; mayManage: boolean }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState<'edit' | 'roles' | 'leave' | null>(null)
  const active = member.status === 'ACTIVE'
  return (
    <li className="row row--between">
      <span>
        <strong>{member.displayName}</strong> <span className="dim">{t(`staff.position.${member.position}`)}</span>{' '}
        {!active && <Badge>{t('staff.former')}</Badge>}
        {active && roles?.length === 0 && <Badge tone="warn">{t('staff.noRole')}</Badge>}
        {roles?.map((role) => (
          <Badge key={role} tone="info">
            {t(`staff.role.${role}`)}
          </Badge>
        ))}
      </span>
      {active && mayManage && (
        <span className="row">
          {roles && (
            <Button small onClick={() => setOpen('roles')}>
              {t('staff.roles')}
            </Button>
          )}
          <Button small onClick={() => setOpen('edit')}>
            {t('app.edit')}
          </Button>
          <Button small variant="danger" onClick={() => setOpen('leave')}>
            {t('staff.deactivate')}
          </Button>
        </span>
      )}
      {open === 'edit' && <MemberSheet member={member} onClose={() => setOpen(null)} />}
      {open === 'roles' && roles && <RolesSheet member={member} roles={roles} onClose={() => setOpen(null)} />}
      {open === 'leave' && <LeaveSheet member={member} onClose={() => setOpen(null)} />}
    </li>
  )
}

/** Found by their exact address, which they have to tell somebody. Nobody can browse accounts. */
function AddSheet({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation()
  const { id, can } = useHere()
  const [email, setEmail] = useState('')
  const [form, setForm] = useState({ name: '', position: 'SERVER', role: 'SERVER' })
  const find = useAction(() => staff.findUser(id, email.trim()), {
    stale: [],
    onDone: (user) => setForm({ ...form, name: user.displayName }),
  })
  const found = find.data
  const mayGiveRoles = can('user:manage')
  const add = useAction(
    async () => {
      const userId = found!.id!.value
      // The role first: giving it twice changes nothing, but the same person cannot be hired twice.
      if (mayGiveRoles && form.role) await staff.giveRole(id, userId, form.role)
      await staff.save(id, { userId: uuid(userId), displayName: form.name.trim(), position: form.position })
    },
    { stale: STALE, onDone: onClose },
  )
  return (
    <Sheet title={t('staff.add')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          find.mutate()
        }}
      >
        <Field label={t('staff.email')} hint={t('staff.emailHint')}>
          <input
            className="input"
            type="email"
            required
            maxLength={254}
            value={email}
            onChange={(e) => {
              setEmail(e.target.value)
              find.reset()
            }}
          />
        </Field>
        <ErrorNotice error={find.error} />
        {!found && (
          <Button type="submit" variant="primary" disabled={find.isPending}>
            {t('staff.find')}
          </Button>
        )}
      </form>
      {found && (
        <form
          onSubmit={(event) => {
            event.preventDefault()
            add.mutate()
          }}
        >
          <Field label={t('staff.name')}>
            <input className="input" required maxLength={80} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
          </Field>
          <div className="pair">
            <Field label={t('staff.positionLabel')}>
              <PositionSelect value={form.position} onChange={(position) => setForm({ ...form, position, role: ROLES.includes(position) ? position : '' })} />
            </Field>
            {mayGiveRoles && (
              <Field label={t('staff.access')} hint={t('staff.accessHint')}>
                <select className="input" value={form.role} onChange={(e) => setForm({ ...form, role: e.target.value })}>
                  <option value="">{t('staff.noAccess')}</option>
                  {ROLES.map((role) => (
                    <option key={role} value={role}>
                      {t(`staff.role.${role}`)}
                    </option>
                  ))}
                </select>
              </Field>
            )}
          </div>
          <ErrorNotice error={add.error} />
          <Button type="submit" variant="primary" full disabled={add.isPending}>
            {t('staff.add')}
          </Button>
        </form>
      )}
    </Sheet>
  )
}

function PositionSelect({ value, onChange }: { value: string; onChange: (position: string) => void }) {
  const { t } = useTranslation()
  return (
    <select className="input" value={value} onChange={(event) => onChange(event.target.value)}>
      {POSITIONS.map((position) => (
        <option key={position} value={position}>
          {t(`staff.position.${position}`)}
        </option>
      ))}
    </select>
  )
}

function MemberSheet({ member, onClose }: { member: StaffMember; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [form, setForm] = useState({ name: member.displayName, position: member.position })
  const save = useAction(
    () => staff.save(id, { id: member.id, userId: member.userId, displayName: form.name.trim(), position: form.position }),
    { stale: STALE, onDone: onClose },
  )
  return (
    <Sheet title={member.displayName} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('staff.name')}>
          <input className="input" required maxLength={80} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
        </Field>
        <Field label={t('staff.positionLabel')}>
          <PositionSelect value={form.position} onChange={(position) => setForm({ ...form, position })} />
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

function RolesSheet({ member, roles, onClose }: { member: StaffMember; roles: string[]; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const me = useSession((s) => s.profile?.id?.value)
  const userId = member.userId!.value
  const change = useAction(
    ({ role, on }: { role: string; on: boolean }) => (on ? staff.giveRole(id, userId, role) : staff.takeRole(id, userId, role)),
    { stale: STALE },
  )
  return (
    <Sheet title={`${t('staff.roles')}: ${member.displayName}`} onClose={onClose}>
      <div className="stack stack--tight">
        {userId === me && <p className="notice notice--warn">{t('staff.ownRoles')}</p>}
        {ROLES.map((role) => (
          <div key={role}>
            <Check label={t(`staff.role.${role}`)} checked={roles.includes(role)} onChange={(on) => !change.isPending && change.mutate({ role, on })} />
            <p className="field__hint flush">{t(`staff.roleHint.${role}`)}</p>
          </div>
        ))}
        <ErrorNotice error={change.error} />
        <p className="dim small">{t('staff.rolesDelay')}</p>
      </div>
    </Sheet>
  )
}

function LeaveSheet({ member, onClose }: { member: StaffMember; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const leave = useAction(() => staff.deactivate(id, member.id!.value), { stale: STALE, onDone: onClose })
  return (
    <Confirm
      title={`${t('staff.deactivate')}: ${member.displayName}`}
      confirm={t('staff.deactivate')}
      busy={leave.isPending}
      error={leave.error}
      onConfirm={() => leave.mutate()}
      onClose={onClose}
    >
      <p className="flush">{t('staff.deactivateHint')}</p>
    </Confirm>
  )
}
