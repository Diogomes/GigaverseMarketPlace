import { describe, expect, it } from 'vitest'
import { isTrustedPaymentUrl } from './payment'

describe('isTrustedPaymentUrl', () => {
  it('aceita páginas HTTPS do Mercado Pago', () => {
    expect(isTrustedPaymentUrl('https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=1')).toBe(true)
    expect(isTrustedPaymentUrl('https://sandbox.mercadopago.com.br/checkout/v1/redirect?pref_id=1')).toBe(true)
  })

  it('recusa outros domínios, HTTP e lixo', () => {
    expect(isTrustedPaymentUrl('http://www.mercadopago.com.br/x')).toBe(false)
    expect(isTrustedPaymentUrl('https://mercadopago.com.br.golpe.com/x')).toBe(false)
    expect(isTrustedPaymentUrl('https://evilmercadopago.com.br/x')).toBe(false)
    expect(isTrustedPaymentUrl('javascript:alert(1)')).toBe(false)
    expect(isTrustedPaymentUrl('não é url')).toBe(false)
  })
})
