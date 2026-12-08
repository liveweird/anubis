/** The Anubis mark (public/favicon.svg: a balance scale on a teal tile, readable on both schemes). */
export default function BrandLogo({ size = 28 }: { size?: number }) {
  // alt="": decorative. The adjacent "Anubis" wordmark names the brand at every call site, so an alt here would make screen readers
  // announce it twice.
  return <img src="/favicon.svg" alt="" style={{ height: size, width: size, display: "block" }} />;
}
