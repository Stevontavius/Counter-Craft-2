"""CC2 Shaders: writes the pack's program files (Overworld, Nether, End) as thin wrappers over shaders/program/.

Each program Iris looks for (gbuffers_terrain.fsh, composite1.fsh ...) is a #version line, the dimension's define and
an #include of its shared source, so one source serves all three dimensions. Run after adding or renaming a program:
    python converter/shaders_wrappers.py
"""
import os

ROOT = os.path.join(os.path.dirname(__file__), '..', 'src', 'client', 'resources', 'cc2shaders', 'shaders')

# program -> (vertex source, fragment source) in shaders/program/
PROGRAMS = {
    'gbuffers_basic': ('basic', 'basic'),
    'gbuffers_textured': ('textured', 'textured'),
    'gbuffers_textured_lit': ('textured', 'textured'),
    'gbuffers_terrain': ('terrain', 'terrain'),
    'gbuffers_block': ('entities', 'entities'),
    'gbuffers_entities': ('entities', 'entities'),
    'gbuffers_hand': ('entities', 'entities'),
    'gbuffers_water': ('terrain', 'water'),
    'gbuffers_hand_water': ('terrain', 'water'),
    'gbuffers_skybasic': ('basic', 'skybasic'),
    'gbuffers_skytextured': ('textured', 'skytextured'),
    'gbuffers_clouds': ('textured', 'clouds'),
    'gbuffers_weather': ('textured', 'weather'),
    'gbuffers_spidereyes': ('textured', 'emissive'),
    'shadow': ('shadow', 'shadow'),
    'composite': ('fullscreen', 'composite'),
    'composite1': ('fullscreen', 'composite1'),
    'composite2': ('fullscreen', 'composite2'),
    'final': ('fullscreen', 'final'),
}
DIMENSIONS = {'': None, 'world-1': 'NETHER', 'world1': 'END'}
# programs drawing the hand (TAA leaves it unjittered)
HAND = {'gbuffers_hand', 'gbuffers_hand_water'}


def main():
    for folder, define in DIMENSIONS.items():
        d = os.path.join(ROOT, folder) if folder else ROOT
        os.makedirs(d, exist_ok=True)
        for program, (vsh, fsh) in PROGRAMS.items():
            for stage, source in (('vsh', vsh), ('fsh', fsh)):
                lines = ['#version 330 compatibility']
                if define:
                    lines.append('#define ' + define)
                if program in HAND:
                    lines.append('#define HAND')
                lines.append('#include "/program/%s.%s.glsl"' % (source, stage))
                with open(os.path.join(d, program + '.' + stage), 'w', newline='\n') as f:
                    f.write('\n'.join(lines) + '\n')
    print('wrote', len(PROGRAMS) * 2 * len(DIMENSIONS), 'program files')


if __name__ == '__main__':
    main()
