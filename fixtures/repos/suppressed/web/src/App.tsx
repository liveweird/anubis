/* eslint-disable react-refresh/only-export-components */
// -- the route table and its component live together on purpose
import { useEffect, useState } from 'react'

export const routes = ['/', '/about']

export function App({ load }: { load: () => Promise<string> }) {
  const [text, setText] = useState('')
  useEffect(() => {
    void load().then(setText)
    // eslint-disable-next-line react-hooks/exhaustive-deps -- load is stable for the life of the page
  }, [])
  useEffect(() => {
    document.title = text
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])
  // @ts-expect-error the legacy global is untyped
  window.legacy = text
  const loose = text as unknown
  // @ts-ignore
  loose.missing()
  return (
    <main>
      {/* eslint-disable-next-line jsx-a11y/no-autofocus */}
      <input autoFocus value={text} readOnly />
    </main>
  )
}
/* eslint-enable react-refresh/only-export-components */
