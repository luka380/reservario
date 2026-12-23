import '@testing-library/jest-dom/vitest'

// jsdom has no layout, and so nothing to scroll.
Element.prototype.scrollIntoView = () => undefined
