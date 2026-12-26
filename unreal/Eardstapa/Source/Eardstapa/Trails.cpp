#include "Trails.h"

#include "Dom/JsonObject.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Misc/CommandLine.h"
#include "Misc/Parse.h"
#include "Place.h"
#include "ProceduralMeshComponent.h"

namespace
{
	constexpr double Thick = 9; // centimetres from the middle of a line to its edges
	const FLinearColor Colours[] = { { 0.05f, 0.6f, 1 }, { 1, 0.12f, 0.6f }, { 1, 0.75f, 0.05f }, { 0.25f, 1, 0.25f }, { 0.6f, 0.3f, 1 }, { 1, 1, 1 } };
}

ATrails::ATrails()
{
	Lines = CreateDefaultSubobject<UProceduralMeshComponent>(TEXT("Lines"));
	RootComponent = Lines;
	Lines->SetCastShadow(false);
	Lines->SetCollisionEnabled(ECollisionEnabled::NoCollision);
}

void ATrails::Draw(const TArray<TSharedPtr<FJsonValue>>& Paths, const APlace& Place)
{
	Lines->SetHiddenInSceneCapture(!FParse::Param(FCommandLine::Get(), TEXT("PathsInCameras")));
	UMaterialInterface* Lamp = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Look/Lamp.Lamp"), nullptr, LOAD_NoWarn);
	for (int32 Path = 0; Path < Paths.Num(); ++Path)
	{
		TArray<FVector> Way;
		for (const TSharedPtr<FJsonValue>& Value : Paths[Path]->AsObject()->GetArrayField(TEXT("points")))
		{
			const TSharedPtr<FJsonObject> Point = Value->AsObject();
			const FVector At = Place.Locate(Point->GetNumberField(TEXT("lat")), Point->GetNumberField(TEXT("lng")), Point->GetNumberField(TEXT("height"))) - FVector(0, 0, 50); // not over the vehicle
			if (Way.IsEmpty() || FVector::Dist(Way.Last(), At) > 2 * Thick)
			{
				Way.Add(At);
			}
		}
		if (Way.Num() < 2)
		{
			continue;
		}
		// Three edges along the way, and a wall between each two
		TArray<FVector> Vertices, Normals;
		TArray<int32> Corners;
		for (int32 I = 0; I < Way.Num(); ++I)
		{
			const FVector Ahead = (Way[FMath::Min(I + 1, Way.Num() - 1)] - Way[FMath::Max(I - 1, 0)]).GetSafeNormal(UE_SMALL_NUMBER, FVector::ForwardVector);
			const FMatrix Turn = FRotationMatrix::MakeFromX(Ahead);
			for (int32 Edge = 0; Edge < 3; ++Edge)
			{
				const FVector Out = Turn.TransformVector(FVector(0, FMath::Sin(Edge * UE_TWO_PI / 3), FMath::Cos(Edge * UE_TWO_PI / 3)));
				Vertices.Add(Way[I] + Out * Thick);
				Normals.Add(Out);
				if (I > 0)
				{
					const int32 Here = 3 * I + Edge, Next = 3 * I + (Edge + 1) % 3;
					Corners.Append({ Here, Next, Here - 3, Next, Next - 3, Here - 3 });
					Corners.Append({ Here, Here - 3, Next, Next, Here - 3, Next - 3 }); // to be seen from either side
				}
			}
		}
		Lines->CreateMeshSection_LinearColor(Path, Vertices, Corners, Normals, TArray<FVector2D>(), TArray<FLinearColor>(), TArray<FProcMeshTangent>(), false);
		if (Lamp)
		{
			UMaterialInstanceDynamic* Mine = UMaterialInstanceDynamic::Create(Lamp, this);
			Mine->SetVectorParameterValue(TEXT("Color"), Colours[Path % UE_ARRAY_COUNT(Colours)]);
			Lines->SetMaterial(Path, Mine);
		}
	}
}
