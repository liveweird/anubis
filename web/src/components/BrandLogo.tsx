/** Decorative because the adjacent wordmark already names the brand. */
export default function BrandLogo({ size = 28 }: { size?: number }) {
  return <span aria-hidden="true" className="brand-logo" style={{ height: size, width: size }} />;
}
