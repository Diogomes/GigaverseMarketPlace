# Publicar a loja em gigaverse3d.com.br — custo mínimo

Custo total: **só o domínio, R$ 40/ano** (Registro.br). Hospedagem, HTTPS, e-mail e banco ficam no plano gratuito.
O Mercado Pago não tem mensalidade: cobra uma taxa por venda aprovada (veja as taxas atuais no painel deles).

| Peça | Serviço | Custo |
|---|---|---|
| Domínio `gigaverse3d.com.br` | Registro.br (oficial do `.br`) | R$ 40/ano |
| Servidor (API + banco + loja) | Oracle Cloud **Always Free** — VM Ampere A1 (ARM) | grátis |
| HTTPS | Caddy + Let's Encrypt (já configurado) | grátis |
| E-mails (cliente + avisos para você) | Resend (100 e-mails/dia, 3.000/mês) | grátis |
| Pagamentos PIX + cartão | Mercado Pago Checkout Pro | taxa por venda |

> Por que não Vercel/Render/etc.? A loja tem backend Java + PostgreSQL. Os planos grátis desses serviços dormem,
> apagam o banco depois de um tempo ou não aceitam Java bem. A VM grátis da Oracle roda o `docker-compose.prod.yml`
> inteiro, sem mudanças, e continua grátis enquanto você não fizer upgrade da conta.

---

## 1. Registrar o domínio (Registro.br)

1. Acesse <https://registro.br>, pesquise `gigaverse3d.com.br` e registre (CPF basta para `.com.br`).
2. Pague a anuidade (R$ 40). Pode pagar 2–5 anos de uma vez para não esquecer a renovação.
3. **Ainda não mexa no DNS** — você vai apontá-lo para o servidor no passo 3.

## 2. Criar o servidor grátis (Oracle Cloud Always Free)

1. Crie a conta em <https://cloud.oracle.com/free>. Ela pede cartão só para verificar identidade; **não faça upgrade
   para conta paga**. Escolha como *home region* **Brazil East (São Paulo)** ou **Brazil Southeast (Vinhedo)** — não dá
   para trocar depois.
2. *Compute → Instances → Create instance*:
   - **Image:** Ubuntu 24.04 (aarch64).
   - **Shape:** *Ampere* → `VM.Standard.A1.Flex` com **1 OCPU e 6 GB** de memória (o limite grátis atual é 2 OCPU/12 GB
     no total). Com 6 GB a loja usa mais de 20% da memória, o que evita a Oracle considerar a VM "ociosa" e desligá-la.
   - **Networking:** marque *Assign a public IPv4 address*.
   - **SSH keys:** gere/baixe a chave (guarde em local seguro).
   - Se der "Out of capacity", tente outro *availability domain* ou repita mais tarde.
3. Libere as portas 80 e 443:
   - *Networking → Virtual cloud networks → (sua VCN) → Security Lists → Default* → *Add Ingress Rules*:
     origem `0.0.0.0/0`, TCP, portas `80` e `443`.
   - No servidor (o Ubuntu da Oracle vem com firewall próprio):
     ```bash
     sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 80 -j ACCEPT
     sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 443 -j ACCEPT
     sudo netfilter-persistent save
     ```
4. Anote o **IP público** da VM.

## 3. Apontar o domínio para o servidor

No Registro.br → seu domínio → *DNS → Editar zona* (use os servidores DNS do próprio Registro.br):

| Tipo | Nome | Valor |
|---|---|---|
| A | *(vazio — o próprio domínio)* | IP público da VM |
| A | `www` | IP público da VM |

A propagação leva de minutos a algumas horas. Teste com `nslookup gigaverse3d.com.br`.

## 4. E-mail: Resend (grátis)

1. Crie a conta em <https://resend.com> → *Domains → Add domain* → `gigaverse3d.com.br`.
2. O Resend mostra registros DNS (MX/TXT de SPF e DKIM). Crie **todos** na mesma zona do Registro.br e clique em
   *Verify*. Adicione também um DMARC simples: TXT em `_dmarc` com `v=DMARC1; p=none;`.
3. *API Keys → Create* (permissão *Sending access*, só esse domínio). Guarde a chave `re_...` — é a senha SMTP.

Isso dá: SMTP `smtp.resend.com`, porta `587`, usuário `resend`, senha = a API key.

> Limite grátis: 100 e-mails/dia. Cada pedido gasta ~3 (cliente + aviso para você + confirmação). Se passar disso,
> o plano pago começa em US$ 20/mês — ou troque por Brevo (300/dia grátis) mudando só as variáveis `SMTP_*`.

## 5. Mercado Pago (PIX + cartão)

1. Entre em <https://www.mercadopago.com.br/developers/panel/app> → *Criar aplicação* → produto **Checkout Pro**.
2. Em *Credenciais de teste*, copie o **Access Token** (`TEST-...`). Use-o primeiro, para testar sem dinheiro real.
3. *Webhooks → Configurar notificações*:
   - URL de produção: `https://gigaverse3d.com.br/api/v1/payments/webhooks/mercadopago`
   - Evento: **Pagamentos**.
   - Salve e copie a **Assinatura secreta** → `MERCADOPAGO_WEBHOOK_SECRET`.
4. Quando os testes passarem, ative as *Credenciais de produção* (o MP pede dados do negócio) e troque o token
   para o `APP_USR-...`.

**Como a segurança funciona** (já implementado):
- O cliente digita cartão/paga PIX **na página do Mercado Pago**. Nenhum dado de cartão passa pela loja.
- O webhook só é aceito com assinatura HMAC válida; mesmo assim, a loja **consulta o pagamento na API do Mercado Pago**
  e confere status, valor e moeda antes de marcar o pedido como pago.
- O retorno do navegador nunca confirma nada. Se o webhook atrasar, a loja consulta o Mercado Pago quando o cliente
  volta e a cada 15 minutos.
- Estorno, chargeback ou mediação geram um e-mail de alerta para você.

## 6. Subir a loja no servidor

Conecte por SSH (`ssh -i chave.key ubuntu@IP`) e rode:

```bash
# Docker
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER && newgrp docker

# Código (repositório privado: use um token de acesso do GitHub com permissão de leitura)
sudo mkdir -p /opt/gigaverse3d && sudo chown $USER /opt/gigaverse3d
git clone https://github.com/Diogomes/GigaverseMarketPlace.git /opt/gigaverse3d
cd /opt/gigaverse3d

# Configuração (segredos ficam SÓ no servidor)
cp .env.prod.example .env.prod
chmod 600 .env.prod
nano .env.prod
```

Preencha no `.env.prod`:

```dotenv
SITE_ADDRESS=gigaverse3d.com.br
PUBLIC_BASE_URL=https://gigaverse3d.com.br
IMAGE_TAG=local
POSTGRES_PASSWORD=<saída de: openssl rand -base64 32>
SMTP_HOST=smtp.resend.com
SMTP_PORT=587
SMTP_USERNAME=resend
SMTP_PASSWORD=re_...sua-api-key...
APP_MAIL_FROM=Gigaverse3D <nao-responda@gigaverse3d.com.br>
APP_NOTIFY_ADMIN_EMAIL=gomes.d.n05@gmail.com
APP_PAYMENTS_PROVIDER=MERCADOPAGO
MERCADOPAGO_ACCESS_TOKEN=TEST-...   # depois APP_USR-...
MERCADOPAGO_WEBHOOK_SECRET=...
APP_STORAGE_TYPE=local
# só na PRIMEIRA subida (remova depois):
APP_BOOTSTRAP_ADMIN_EMAIL=gomes.d.n05@gmail.com
APP_BOOTSTRAP_ADMIN_PASSWORD=<senha forte, 12+ caracteres>
APP_BOOTSTRAP_ADMIN_NAME=Diogo
```

Depois:

```bash
# compila as imagens no próprio servidor (ARM) — a primeira vez leva uns 10 minutos
docker compose -f docker-compose.prod.yml --env-file .env.prod build
docker compose -f docker-compose.prod.yml --env-file .env.prod up -d
docker compose -f docker-compose.prod.yml --env-file .env.prod logs -f api   # Ctrl+C para sair
```

Abra <https://gigaverse3d.com.br> — o cadeado HTTPS aparece sozinho em ~1 minuto (Caddy + Let's Encrypt).

**Depois do primeiro login como admin:** apague as 3 linhas `APP_BOOTSTRAP_ADMIN_*` do `.env.prod` e rode o
`up -d` de novo.

Atualizar a loja depois de mudanças no código:

```bash
cd /opt/gigaverse3d && git pull
docker compose -f docker-compose.prod.yml --env-file .env.prod up -d --build
```

## 7. Testar antes de vender de verdade

1. Com o token `TEST-...`, crie no painel do MP um **comprador de teste** (*Contas de teste*) e entre com ele numa
   janela anônima.
2. Faça um pedido com PIX e outro com cartão de teste (o MP lista números de cartão de teste na documentação).
3. Confira: o pedido vira **"Pagamento confirmado"** sozinho, o cliente recebe o e-mail e **você recebe o aviso
   "💰 Pagamento confirmado"** em gomes.d.n05@gmail.com.
4. Envie uma pergunta em `/contato` e confira que chega no seu Gmail. Clicar em "Responder" responde direto ao cliente.
5. Tudo certo → troque para o token `APP_USR-...` e reinicie (`up -d`).

## 8. Segurança — checklist

- [ ] `.env.prod` com `chmod 600`, nunca no Git (já está no `.gitignore`).
- [ ] Porta 8080 e 5432 **não** liberadas na Oracle (só 80 e 443; o compose já não publica outras).
- [ ] SSH só com chave (padrão da Oracle). Opcional: `sudo apt install fail2ban`.
- [ ] Backups: `infra/backup/backup.sh` diário via `crontab` (veja `BACKUP_RESTORE.md`). Guarde cópias fora da VM.
- [ ] Atualizações do sistema: `sudo apt update && sudo apt upgrade` uma vez por mês.
- [ ] Credenciais do Mercado Pago e API key do Resend só no `.env.prod`; troque-as se vazarem.
- [ ] Textos de privacidade/termos revisados (D-P07) antes de abrir ao público.
