// PayWatch logo: a shield with an eye ("watching over your payments"). Inline SVG, takes the text colour.
export function Logo({ size = 32 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 48 48" role="img" aria-label="PayWatch logo" className="logo">
      <path d="M24 3 6 10v13c0 11 7.5 19.5 18 22 10.5-2.5 18-11 18-22V10L24 3Z" fill="var(--logo-shield)" />
      <path d="M10 24.5c3.5-5.5 8-8.2 14-8.2s10.5 2.700 14 8.200c-3.500 5.500-8 8.200-14 8.200s-10.500-2.700-14-8.200Z"
            fill="none" stroke="#fff" strokeWidth="2.200" strokeLinejoin="round" />
      <circle cx="24" cy="24.500" r="4.600" fill="var(--logo-eye)" />
      <circle cx="25.800" cy="22.800" r="1.400" fill="#fff" />
    </svg>
  );
}
