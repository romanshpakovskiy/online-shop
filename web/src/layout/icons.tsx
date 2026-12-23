// Иконки — набор <symbol> перенесён из design/mockups/variant-4.html.
// SvgSymbols рендерится один раз в каркасе приложения, Icon ссылается на символы по id.

export type IconName = 'apple' | 'in' | 'bag' | 'sync' | 'card' | 'wallet' | 'back';

export function Icon({ name, className = 'ic' }: { name: IconName; className?: string }) {
  return (
    <svg className={className} aria-hidden="true" focusable="false">
      <use href={`#i-${name}`} />
    </svg>
  );
}

export function SvgSymbols() {
  return (
    <svg width="0" height="0" style={{ position: 'absolute' }} aria-hidden="true" focusable="false">
      <symbol id="i-apple" viewBox="0 0 24 24">
        <path d="M12.152 6.896c-.948 0-2.415-1.078-3.96-1.04-2.04.027-3.91 1.183-4.961 3.014-2.117 3.675-.546 9.103 1.519 12.09 1.013 1.454 2.208 3.09 3.792 3.039 1.52-.065 2.09-.987 3.935-.987 1.831 0 2.35.987 3.96.948 1.637-.026 2.676-1.48 3.676-2.948 1.156-1.688 1.636-3.325 1.662-3.415-.039-.013-3.182-1.221-3.22-4.857-.026-3.04 2.48-4.494 2.597-4.559-1.429-2.09-3.623-2.324-4.39-2.376-2-.156-3.675 1.09-4.61 1.09zM15.53 3.83c.843-1.012 1.4-2.427 1.245-3.83-1.207.052-2.662.805-3.532 1.818-.78.896-1.454 2.338-1.273 3.714 1.338.104 2.715-.688 3.559-1.701" />
      </symbol>
      <symbol id="i-in" viewBox="0 0 24 24">
        <path d="M17 7 7 17M7 17V9M7 17h8" />
      </symbol>
      <symbol id="i-bag" viewBox="0 0 24 24">
        <path d="M5 8h14l-1.2 12H6.2L5 8z" />
        <path d="M9 8V6.5a3 3 0 0 1 6 0V8" />
      </symbol>
      <symbol id="i-sync" viewBox="0 0 24 24">
        <path d="M20 12a8 8 0 0 1-13.7 5.6M4 12a8 8 0 0 1 13.7-5.6" />
        <path d="M20 4v5h-5M4 20v-5h5" />
      </symbol>
      <symbol id="i-card" viewBox="0 0 24 24">
        <rect x="3" y="6" width="18" height="13" rx="2" />
        <path d="M3 10h18" />
      </symbol>
      <symbol id="i-wallet" viewBox="0 0 24 24">
        <path d="M4 7a2 2 0 0 1 2-2h12v3" />
        <rect x="4" y="8" width="16" height="11" rx="2" />
        <path d="M16 13.5h2" />
      </symbol>
      <symbol id="i-back" viewBox="0 0 24 24">
        <path d="M15 5l-7 7 7 7" />
      </symbol>
    </svg>
  );
}
