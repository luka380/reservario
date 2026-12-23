import { execFileSync } from 'node:child_process'
import { API } from './api'

/** An empty room to begin with: the demo, and earlier runs of these tests, leave tables taken. */
export default function globalSetup() {
  // The pictures are of a full room.
  if (process.env['SCREENSHOTS']) return
  execFileSync('node', ['../deploy/seed/reset.mjs', '--api', API], { stdio: 'inherit' })
}
