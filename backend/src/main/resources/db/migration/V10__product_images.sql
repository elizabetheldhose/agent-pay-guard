-- Point existing (already seeded) products at the processed store images.
-- Fresh databases get the same paths from seed/products.json; this is a no-op there.
UPDATE product
SET image_url = '/products/' || slug || '.webp'
WHERE image_url IS NULL
  AND slug IN (
    'alphonso-mango',
    'robusta-banana',
    'kashmir-apple',
    'mosambi',
    'green-grapes',
    'tomato-local',
    'potato',
    'onion-red',
    'spinach-bunch',
    'cucumber',
    'whole-milk',
    'farm-eggs',
    'paneer',
    'greek-yoghurt',
    'sourdough-loaf',
    'whole-wheat-bread',
    'butter-croissant',
    'basmati-rice',
    'toor-dal',
    'atta',
    'cold-pressed-groundnut-oil',
    'masala-oats',
    'roasted-makhana',
    'dark-chocolate',
    'filter-coffee',
    'darjeeling-tea',
    'tender-coconut-water',
    'dishwash-liquid',
    'laundry-detergent',
    'bamboo-tissues',
    'premium-dairy-pack'
  );
