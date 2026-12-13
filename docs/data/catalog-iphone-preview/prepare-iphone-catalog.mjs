import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'

const pilotModels = ['iPhone 13', 'iPhone 14 Pro Max', 'iPhone 15 Pro Max', 'iPhone 16 Pro Max']
const conditions = { new: 'NEW', used: 'USED' }

function normalizeTitle(value) {
  return value
    .normalize('NFD')
    .replace(/\p{Diacritic}/gu, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, ' ')
    .trim()
}

function extractObservation(row) {
  if (
    row.source !== 'chotot' ||
    row.categoryId !== 'dien-thoai' ||
    row.rawCategory !== 'Điện thoại' ||
    row.brand !== 'Apple' ||
    !Number.isSafeInteger(row.priceVnd) ||
    row.priceVnd <= 0 ||
    !Object.hasOwn(conditions, row.condition) ||
    !Number.isFinite(Date.parse(row.crawledAt)) ||
    typeof row.title !== 'string' ||
    !/^\d+$/.test(row.externalId ?? '')
  ) return null

  const model = row.specs?.['Dòng máy']
  const capacity = /^([1-9]\d*)\s*(GB|TB)$/i.exec(row.specs?.['Dung lượng'] ?? '')
  if (!pilotModels.includes(model) || !capacity) return null

  const title = normalizeTitle(row.title)
  const modelInTitle = /\biphone (?:13|14|15|16)(?: pro max| pro| plus| mini)?\b/.exec(title)
  const capacityInTitle = [...title.matchAll(/\b([1-9]\d*)\s*(gb|tb)\b/g)]
  const [, amount, unit] = capacity
  if (
    modelInTitle?.[0] !== normalizeTitle(model) ||
    !capacityInTitle.some(([, n, u]) => n === amount && u === unit.toLowerCase()) ||
    capacityInTitle.some(([, n, u]) => n !== amount || u !== unit.toLowerCase()) ||
    /\b(op lung|kinh cuong luc|man hinh thay the|linh kien|tra gop tu|dat coc)\b/.test(title)
  ) return null

  const storage = `${amount} ${unit.toUpperCase()}`
  const variantKey = `apple-${normalizeTitle(model).replaceAll(' ', '-')}-${amount}${unit.toLowerCase()}`
  return {
    variant: { key: variantKey, brand: 'Apple', model, storage },
    observation: {
      variantKey,
      source: 'CHOTOT',
      externalId: String(row.externalId),
      url: `https://www.chotot.com/${row.externalId}.htm`,
      kind: 'MARKETPLACE_ASK',
      condition: conditions[row.condition],
      priceVnd: row.priceVnd,
      observedAt: new Date(row.crawledAt).toISOString(),
    },
  }
}

const args = process.argv.slice(2)
const input = args.find((arg) => arg !== '--sql')
const inputPath = input
  ? resolve(input)
  : new URL('../ecommerce-catalog.json', import.meta.url)
const { products } = JSON.parse(await readFile(inputPath, 'utf8'))
if (!Array.isArray(products)) throw new Error('Expected an export containing a products array')

const variants = new Map()
const latestByListing = new Map()
for (const row of products) {
  if (!row || typeof row !== 'object') continue
  const result = extractObservation(row)
  if (!result) continue
  const { variant, observation } = result
  const previous = latestByListing.get(observation.externalId)
  if (previous && previous.observedAt >= observation.observedAt) continue
  variants.set(variant.key, variant)
  latestByListing.set(observation.externalId, observation)
}

const observations = [...latestByListing.values()]
const observedVariants = new Set(observations.map(({ variantKey }) => variantKey))
const catalog = {
  variants: [...variants.values()].filter(({ key }) => observedVariants.has(key)),
  observations,
}

if (!args.includes('--sql')) {
  console.log(JSON.stringify(catalog, null, 2))
} else {
  if (!catalog.variants.length) throw new Error('No iPhone variants passed validation')
  const payload = JSON.stringify(catalog).replaceAll("'", "''")
  console.log(`BEGIN;
SET LOCAL standard_conforming_strings = on;
SET LOCAL lock_timeout = '5s';

CREATE TEMP TABLE catalog_import_payload (chosen_category uuid NOT NULL, body jsonb NOT NULL)
ON COMMIT DROP;

INSERT INTO catalog_import_payload (chosen_category, body) VALUES (
    (SELECT phone.id FROM categories phone JOIN categories parent ON parent.id = phone.parent_id
     WHERE phone.name = 'Điện thoại' AND phone.status = 'ACTIVE'
       AND parent.name = 'Đồ điện tử' AND parent.parent_id IS NULL AND parent.status = 'ACTIVE'),
    '${payload}'::jsonb
);

INSERT INTO catalog_variants (variant_key, category_id, brand, model, storage)
SELECT variant.key, payload.chosen_category, variant.brand, variant.model, variant.storage
FROM catalog_import_payload payload
CROSS JOIN LATERAL jsonb_to_recordset(payload.body->'variants')
    AS variant(key text, brand text, model text, storage text)
ON CONFLICT (variant_key) DO NOTHING;

INSERT INTO catalog_price_observations (
    source, source_listing_id, observed_at, variant_key, condition, price_kind, price_vnd, source_url
)
SELECT observation.source, observation."externalId", observation."observedAt", observation."variantKey",
       observation.condition, observation.kind, observation."priceVnd", observation.url
FROM catalog_import_payload payload
CROSS JOIN LATERAL jsonb_to_recordset(payload.body->'observations')
    AS observation(source text, "externalId" text, "observedAt" timestamptz, "variantKey" text,
                   condition text, kind text, "priceVnd" bigint, url text)
JOIN catalog_variants variant ON variant.variant_key = observation."variantKey"
    AND variant.category_id = payload.chosen_category
ON CONFLICT (source, source_listing_id, observed_at) DO NOTHING;

COMMIT;`)
}
