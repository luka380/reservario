import { execFileSync } from 'node:child_process'

/**
 * A known dining room before the suite starts.
 *
 * Running the app leaves tables occupied and bills open, and these tests do too. Without a
 * reset the second run finds no free table and fails for reasons that have nothing to do
 * with the code under test — the classic end-to-end suite that only works once.
 */
export default function globalSetup() {
  try {
    const output = execFileSync('node', ['../deploy/seed/reset.mjs'], { encoding: 'utf8' })
    process.stdout.write(output)
  } catch (failure) {
    // A stack that is not running is worth saying out loud, but the tests will say it too.
    process.stdout.write(`could not reset the demo data: ${String(failure)}\n`)
  }
}
