import { expect, test } from './fixtures'
import { SLUG } from './accounts'
import { expectSignedIn } from './helpers'

/** Every staff screen has to be reachable by somebody who has never been told its address. */
test('the header takes each role to the screens it works in', async ({ as }) => {
  const server = await as('server')
  await server.goto('/')
  await expectSignedIn(server)
  await expect(server.getByRole('link', { name: 'Sala' })).toBeVisible()
  await expect(server.getByRole('link', { name: 'Uprava' })).toHaveCount(0)
  await server.getByRole('link', { name: 'Sala' }).click()
  await expect(server).toHaveURL(new RegExp(`/sala/${SLUG}$`))

  const host = await as('host')
  await host.goto('/')
  await host.getByRole('link', { name: 'Danas' }).click()
  await expect(host).toHaveURL(new RegExp(`/sala/${SLUG}/danas$`))

  const manager = await as('manager')
  await manager.goto('/')
  await manager.getByRole('link', { name: 'Uprava' }).click()
  await expect(manager.getByRole('heading', { name: 'Tri šešira' })).toBeVisible()
})

test('a guest sees no staff links, and is told about their booking', async ({ as }) => {
  const guest = await as('guest')
  await guest.goto('/')
  await expectSignedIn(guest)
  await expect(guest.getByRole('link', { name: 'Sala' })).toHaveCount(0)

  await guest.getByRole('button', { name: /^Obaveštenja/ }).click()
  await expect(guest.getByRole('region', { name: 'Obaveštenja' }).getByRole('listitem').first()).toBeVisible()
})
