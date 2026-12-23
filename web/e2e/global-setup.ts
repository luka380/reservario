import { execFileSync } from 'node:child_process'
import { API } from './api'

/** An empty room to begin with: the demo, and earlier runs of these tests, leave tables taken. */
export default function globalSetup() {
  if (process.env['E2E_KEEP']) return
  execFileSync('node', ['../deploy/seed/reset.mjs', '--api', API], { stdio: 'inherit' })
}
