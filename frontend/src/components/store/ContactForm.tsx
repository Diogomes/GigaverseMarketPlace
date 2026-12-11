import { zodResolver } from '@hookform/resolvers/zod'
import { Send } from 'lucide-react'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { z } from 'zod'
import { useAuth } from '../../auth/AuthProvider'
import { applyApiErrors } from '../../pages/auth/formErrors'
import { buttonClass } from '../ui/button'
import { InputField, TextareaField } from '../ui/Field'
import { Notice } from '../ui/Notice'
import { apiSend } from '../../lib/api'

// Validação no cliente só melhora a experiência; o backend revalida tudo.
const contactSchema = z.object({
  name: z.string().trim().min(2, { error: 'Informe seu nome.' }).max(120),
  email: z.email({ error: 'Informe um e-mail válido.' }),
  phone: z.string().trim().max(30, { error: 'Telefone muito longo.' }),
  message: z
    .string()
    .trim()
    .min(10, { error: 'Escreva pelo menos 10 caracteres.' })
    .max(3000, { error: 'Máximo de 3000 caracteres.' }),
  website: z.string().max(200),
})

type ContactInput = z.infer<typeof contactSchema>

/** Formulário "Fale conosco": a mensagem chega por e-mail para a loja, que responde direto ao cliente. */
export function ContactForm() {
  const { user } = useAuth()
  const [sent, setSent] = useState<string | null>(null)
  const [formError, setFormError] = useState<string | null>(null)
  const {
    register,
    handleSubmit,
    setError,
    reset,
    formState: { errors, isSubmitting },
  } = useForm<ContactInput>({
    resolver: zodResolver(contactSchema),
    defaultValues: { name: user?.fullName ?? '', email: user?.email ?? '', phone: '', message: '', website: '' },
  })

  async function onSubmit(data: ContactInput) {
    setFormError(null)
    try {
      const res = await apiSend<{ message: string }>('POST', '/api/v1/contact', {
        ...data,
        phone: data.phone || null,
      })
      setSent(res.message)
      reset({ ...data, message: '' })
    } catch (e) {
      setFormError(applyApiErrors(e, setError, ['name', 'email', 'phone', 'message']))
    }
  }

  if (sent) {
    return (
      <div className="flex flex-col gap-4">
        <Notice>{sent}</Notice>
        <button type="button" className={buttonClass('outline', 'md')} onClick={() => setSent(null)}>
          Enviar outra mensagem
        </button>
      </div>
    )
  }

  return (
    <form noValidate className="flex flex-col gap-4 text-fg" onSubmit={handleSubmit(onSubmit)}>
      {formError && (
        <p role="alert" className="rounded-lg border border-danger/40 bg-danger/10 px-3 py-2 text-sm text-danger">
          {formError}
        </p>
      )}
      <div className="grid gap-4 sm:grid-cols-2">
        <InputField
          id="contact-name"
          label="Nome"
          autoComplete="name"
          error={errors.name?.message}
          {...register('name')}
        />
        <InputField
          id="contact-email"
          label="E-mail"
          type="email"
          autoComplete="email"
          error={errors.email?.message}
          hint="Responderemos neste e-mail."
          {...register('email')}
        />
      </div>
      <InputField
        id="contact-phone"
        label="Telefone / WhatsApp (opcional)"
        type="tel"
        autoComplete="tel"
        error={errors.phone?.message}
        {...register('phone')}
      />
      <TextareaField
        id="contact-message"
        label="Sua pergunta ou mensagem"
        rows={6}
        placeholder="Ex.: vocês fazem essa peça em outra cor? Qual o prazo para um projeto personalizado?"
        error={errors.message?.message}
        {...register('message')}
      />
      {/* campo-isca: invisível para pessoas, robôs costumam preencher */}
      <div aria-hidden="true" className="absolute -left-[9999px] h-px w-px overflow-hidden">
        <label htmlFor="contact-website">Não preencha</label>
        <input id="contact-website" tabIndex={-1} autoComplete="off" {...register('website')} />
      </div>
      <button type="submit" disabled={isSubmitting} className={buttonClass('primary', 'lg', 'self-start')}>
        <Send aria-hidden className="size-4" />
        {isSubmitting ? 'Enviando…' : 'Enviar mensagem'}
      </button>
    </form>
  )
}
