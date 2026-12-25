#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Trails.generated.h"

class APlace;
class FJsonValue;

/** The ways that the vehicles of a recorded flight go, as thin lines in the air, a colour for each: `paths` in
    docs/companion.md. The cameras of the drones don't see them, unless with -PathsInCameras. */
UCLASS()
class ATrails : public AActor
{
	GENERATED_BODY()

public:
	ATrails();
	void Draw(const TArray<TSharedPtr<FJsonValue>>& Paths, const APlace& Place);

private:
	UPROPERTY()
	TObjectPtr<class UProceduralMeshComponent> Lines;
};
