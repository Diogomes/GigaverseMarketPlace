/** Só redireciona o navegador para páginas de pagamento HTTPS do Mercado Pago (defesa contra URL adulterada). */
const TRUSTED_HOSTS = [/(^|\.)mercadopago\.com(\.br)?$/, /(^|\.)mercadolivre\.com(\.br)?$/, /(^|\.)mercadolibre\.com$/]

export function isTrustedPaymentUrl(url: string): boolean {
  try {
    const u = new URL(url)
    return u.protocol === 'https:' && TRUSTED_HOSTS.some((re) => re.test(u.hostname))
  } catch {
    return false
  }
}
