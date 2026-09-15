CREATE CONSTRAINT product_id IF NOT EXISTS FOR (p:Product) REQUIRE p.id IS UNIQUE;
CREATE CONSTRAINT category_id IF NOT EXISTS FOR (c:Category) REQUIRE c.id IS UNIQUE;
CREATE INDEX product_name IF NOT EXISTS FOR (p:Product) ON (p.name);
CREATE INDEX category_name IF NOT EXISTS FOR (c:Category) ON (c.name);
MERGE (p:Product {id: 'seed-product-1'})
  ON CREATE SET p.name = 'Starter product', p.description = 'RagPOS seed product';
MERGE (c:Category {id: 'seed-category-1'})
  ON CREATE SET c.name = 'General';
MERGE (p)-[:IN_CATEGORY]->(c);
