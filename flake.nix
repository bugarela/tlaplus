{
  description = "TLA+ Tools build environment";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    flake-utils.url = "github:numtide/flake-utils";
  };

  outputs = { self, nixpkgs, flake-utils }:
    flake-utils.lib.eachDefaultSystem (system:
      let
        pkgs = nixpkgs.legacyPackages.${system};

        # Java 11 is required for building TLA+ tools
        jdk = pkgs.jdk11;

      in
      {
        devShells.default = pkgs.mkShell {
          buildInputs = with pkgs; [
            jdk           # Java Development Kit 11
            ant           # Apache Ant build tool
            maven         # Apache Maven (needed for full toolbox build)
            git           # Version control
          ];

          shellHook = ''
            echo "TLA+ Tools Development Environment"
            echo "=================================="
            echo "Java version: $(java -version 2>&1 | head -n 1)"
            echo "Ant version: $(ant -version)"
            echo "Maven version: $(mvn -version | head -n 1)"
            echo ""
            echo "To build tla2tools.jar"
            echo "  cd tlatools/org.lamport.tlatools"
            echo "  ant -f customBuild.xml info compile compile-test dist"
            echo ""
            echo "The compiled tla2tools.jar will be at:"
            echo "  tlatools/org.lamport.tlatools/dist/tla2tools.jar"
            echo ""
            echo "To run it:"
            echo "  java -cp dist/tla2tools.jar tlc2.TLC YourSpec.tla"
          '';

          # Set JAVA_HOME for tools that need it
          JAVA_HOME = "${jdk}";
        };

        # Optional: you can also define a package to build tla2tools.jar
        packages.tla2tools = pkgs.stdenv.mkDerivation {
          pname = "tla2tools";
          version = "unstable-${builtins.substring 0 8 self.lastModifiedDate or "unknown"}";

          src = ./.;

          nativeBuildInputs = [ jdk pkgs.ant ];

          buildPhase = ''
            cd tlatools/org.lamport.tlatools
            ant -f customBuild.xml compile dist
          '';

          installPhase = ''
            mkdir -p $out/share/java
            cp dist/tla2tools.jar $out/share/java/

            mkdir -p $out/bin
            cat > $out/bin/tlc <<EOF
            #!${pkgs.bash}/bin/bash
            exec ${jdk}/bin/java -cp $out/share/java/tla2tools.jar tlc2.TLC "\$@"
            EOF
            chmod +x $out/bin/tlc

            cat > $out/bin/tla2tools <<EOF
            #!${pkgs.bash}/bin/bash
            exec ${jdk}/bin/java -jar $out/share/java/tla2tools.jar "\$@"
            EOF
            chmod +x $out/bin/tla2tools
          '';

          meta = with pkgs.lib; {
            description = "TLA+ Tools";
            license = licenses.mit;
            platforms = platforms.all;
          };
        };

        packages.default = self.packages.${system}.tla2tools;
      }
    );
}
