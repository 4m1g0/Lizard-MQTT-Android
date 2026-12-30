meta:
  id: soil
  endian: be
doc: Frame of the soil probe
seq:
  - id: magic
    contents: [0xA5]
  - id: probe
    type: u1
  - id: moisture_raw
    type: u2
  - id: temperature_raw
    type: s2
instances:
  moisture:
    value: moisture_raw / 10.0
  temperature:
    value: temperature_raw / 100.0
